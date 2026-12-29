package com.ishland.flowsched.scheduler;

import com.ishland.flowsched.structs.OneTaskAtATimeExecutor;
import com.ishland.flowsched.util.Assertions;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.schedulers.Schedulers;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.Pair;
import it.unimi.dsi.fastutil.objects.Object2ReferenceFunction;
import it.unimi.dsi.fastutil.objects.Object2ReferenceLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMap;
import it.unimi.dsi.fastutil.objects.ObjectBidirectionalIterator;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

public class ItemHolder<K, V, Ctx, UserData> {

    private static final VarHandle FUTURES_HANDLE = MethodHandles.arrayElementVarHandle(CompletableFuture[].class);
    private static final AtomicIntegerFieldUpdater<ItemHolder> SCHEDULED_DIRTY_UPDATER =
            AtomicIntegerFieldUpdater.newUpdater(ItemHolder.class, "scheduledDirty");

    public static final IllegalStateException UNLOADED_EXCEPTION = new IllegalStateException("Not loaded");
    private static final CompletableFuture<Void> UNLOADED_FUTURE = CompletableFuture.failedFuture(UNLOADED_EXCEPTION);
    private static final CompletableFuture<Void> COMPLETED_VOID_FUTURE = CompletableFuture.completedFuture(null);

    @SuppressWarnings("PointlessBitwiseExpression")
    public static final int FLAG_REMOVED = 1 << 0;
    public static final int FLAG_BROKEN = 1 << 1;
    public static final int FLAG_HAVE_RETRIED = 1 << 2;

    private final K key;
    private final ItemStatus<K, V, Ctx> unloadedStatus;
    private final AtomicReference<V> item = new AtomicReference<>();
    private final AtomicReference<UserData> userData = new AtomicReference<>();
    private final BusyRefCounter busyRefCounter = new BusyRefCounter();
    private volatile Pair<Cancellable, ItemStatus<K, V, Ctx>> runningAction = null;
    private final TicketSet<K, V, Ctx> tickets;
    private volatile ItemStatus<K, V, Ctx> status = null;
    private final KeyStatusPair<K, V, Ctx>[][] requestedDependencies;
    private final Dependency<K, V, Ctx, UserData>[][] requestedEntries;
    private final CompletableFuture<Void>[] futures;
    private final AtomicInteger flags = new AtomicInteger(0);
    private volatile int scheduledDirty = 0;
    private final OneTaskAtATimeExecutor criticalSectionExecutor;
    private final Scheduler criticalSectionScheduler;
    private final DependencyMap<K, Dependency<K, V, Ctx, UserData>> dependencyRefCnts = new DependencyMap<>();
    private boolean dependencyDirty = false;
    private Object pinnedDependencyView;
    private DependencyBatch batch;
    private Dependency<K, V, Ctx, UserData>[] lastEntries;
    private final Object2ReferenceFunction<K, Dependency<K, V, Ctx, UserData>> dependencyCreate =
            k -> new Dependency<>();

    ItemHolder(ItemStatus<K, V, Ctx> initialStatus, K key, ObjectFactory objectFactory, Executor backgroundExecutor) {
        this.unloadedStatus = Objects.requireNonNull(initialStatus);
        this.status = this.unloadedStatus;
        this.key = Objects.requireNonNull(key);
        this.tickets = new TicketSet<>(this.unloadedStatus, objectFactory);

        ItemStatus<K, V, Ctx>[] allStatuses = initialStatus.getAllStatuses();
        Assertions.assertTrue(allStatuses.length <= Long.SIZE, "Too many statuses");
        this.futures = new CompletableFuture[allStatuses.length];
        this.requestedDependencies = new KeyStatusPair[allStatuses.length][];
        this.requestedEntries = new Dependency[allStatuses.length][];
        for (int i = 0, allStatusesLength = allStatuses.length; i < allStatusesLength; i++) {
            this.futures[i] = UNLOADED_FUTURE;
            this.requestedDependencies[i] = null;
        }
        this.criticalSectionExecutor = new OneTaskAtATimeExecutor(new ConcurrentLinkedQueue<>(), backgroundExecutor);
        this.criticalSectionScheduler = Schedulers.from(this.criticalSectionExecutor);
        VarHandle.fullFence();
    }

    private void createFutures() {
        final ItemStatus<K, V, Ctx> targetStatus = this.getTargetStatus();
        for (int i = this.unloadedStatus.ordinal() + 1; i <= targetStatus.ordinal(); i++) {
            if (this.futures[i] == UNLOADED_FUTURE) this.futures[i] = new CompletableFuture<>();
        }
    }

    public ItemStatus<K, V, Ctx> getTargetStatus() {
        synchronized (this) {
            return this.tickets.getTargetStatus();
        }
    }

    public ItemStatus<K, V, Ctx> getStatus() {
        return this.status;
    }

    public synchronized boolean isBusy() {
        assertOpen();
        return busyRefCounter.isBusy();
    }

    public ItemStatus<K, V, Ctx> changingStatusTo() {
        assertOpen();
        final Pair<Cancellable, ItemStatus<K, V, Ctx>> pair = this.runningAction;
        return pair != null ? pair.right() : null;
    }

    public boolean addTicket(ItemStatus<K, V, Ctx> targetStatus, ItemTicket ticket) {
        assertOpen();
        Objects.requireNonNull(ticket);
        boolean needConsumption;
        final boolean targetChanged;
        synchronized (this) {
            final boolean add = this.tickets.checkAdd(targetStatus, ticket);
            if (!add) {
                throw new IllegalStateException("Ticket already exists");
            }
            final var previousTarget = this.getTargetStatus();
            this.tickets.addUnchecked(targetStatus);
            targetChanged = this.getTargetStatus() != previousTarget;
            createFutures();
            final var current = this.getStatus();
            final var projected = this.changingStatusTo();
            needConsumption = targetStatus.ordinal() <= (projected == null ? current.ordinal() : Math.min(current.ordinal(), projected.ordinal()));
        }

        if (needConsumption) {
            ticket.consumeCallback();
        }
        this.validateRequestedFutures(targetStatus);
        return targetChanged;
    }

    private Dependent addDependent(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler, ItemStatus<K, V, Ctx> targetStatus, ItemTicket ticket) {
        final boolean reached;
        final boolean targetChanged;
        synchronized (this) {
            if (!isOpen()) return Dependent.RELEASED;
            final var previousTarget = this.tickets.getTargetStatus();
            this.tickets.addUnchecked(targetStatus);
            targetChanged = this.tickets.getTargetStatus() != previousTarget;
            if (targetChanged) createFutures();
            reached = hasReached(targetStatus);
            if (!reached && ticket != null) this.tickets.awaitStatus(targetStatus, ticket);
        }

        if (targetChanged) {
            this.markDirty(scheduler);
        }
        return reached ? Dependent.REACHED : Dependent.WAITING;
    }

    private enum Dependent {
        RELEASED, REACHED, WAITING
    }

    void removeDependent(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler, ItemStatus<K, V, Ctx> targetStatus, K dependent) {
        assertOpen();
        final boolean targetChanged;
        synchronized (this) {
            this.tickets.stopWaiting(targetStatus, dependent);
            final var previousTarget = this.tickets.getTargetStatus();
            this.tickets.removeUnchecked(targetStatus);
            targetChanged = this.tickets.getTargetStatus() != previousTarget;
        }
        if (targetChanged) {
            this.tryMarkDirty(scheduler);
        }
    }

    private synchronized boolean awaitDependency(ItemStatus<K, V, Ctx> target, ItemTicket ticket) {
        return !hasReached(target) && this.tickets.replaceWaiting(target, ticket);
    }

    private synchronized boolean hasReached(ItemStatus<K, V, Ctx> target) {
        final var current = this.getStatus();
        final var projected = this.changingStatusTo();
        return target.ordinal() <= (projected == null ? current.ordinal() : Math.min(current.ordinal(), projected.ordinal()));
    }

    public boolean removeTicket(ItemStatus<K, V, Ctx> targetStatus, ItemTicket ticket) {
        assertOpen();
        synchronized (this) {
            final boolean remove = this.tickets.checkRemove(targetStatus, ticket);
            if (!remove) {
                throw new IllegalStateException("Ticket does not exist");
            }
            final var previousTarget = this.getTargetStatus();
            this.tickets.removeUnchecked(targetStatus);
            return this.getTargetStatus() != previousTarget;
        }
    }

    public void swapTicket(ItemStatus<K, V, Ctx> origStatus, ItemTicket orig, ItemStatus<K, V, Ctx> targetStatus, ItemTicket ticket) {
        assertOpen();
        boolean needConsumption;
        synchronized (this) {
            final boolean add = this.tickets.checkAdd(targetStatus, ticket);
            if (!add) {
                throw new IllegalStateException("Ticket already exists");
            }
            final boolean remove = this.tickets.checkRemove(origStatus, orig);
            if (!remove) {
                boolean value = this.tickets.checkRemove(targetStatus, ticket);
                Assertions.assertTrue(value);
                throw new IllegalStateException("Ticket does not exist");
            }
            this.tickets.addUnchecked(targetStatus);
            this.tickets.removeUnchecked(origStatus);
            createFutures();
            needConsumption = hasReached(targetStatus);
        }

        if (needConsumption) {
            ticket.consumeCallback();
        }
        this.validateRequestedFutures(targetStatus);
    }

    public void submitOp(CompletionStage<Void> op) {
        assertOpen();
        this.busyRefCounter.incrementRefCount();
        op.whenComplete((unused, throwable) -> this.busyRefCounter.decrementRefCount());
    }

    public void subscribeOp(Completable op) {
        assertOpen();
        this.busyRefCounter.incrementRefCount();
        op.onErrorComplete().subscribe(this.busyRefCounter::decrementRefCount);
    }

    BusyRefCounter busyRefCounter() {
        return this.busyRefCounter;
    }

    public void finishAction() {
        assertOpen();
        Assertions.assertTrue(this.runningAction != null, "No action is present when trying to finish an action");
        this.runningAction = null;
    }

    public void submitAction(Cancellable cancellation, ItemStatus<K, V, Ctx> status) {
        assertOpen();
        Assertions.assertTrue(this.runningAction == null, "Only one action can happen at a time");
        this.runningAction = Pair.of(cancellation, status);
    }

    public void tryCancelAction() {
        assertOpen();
        final Pair<Cancellable, ItemStatus<K, V, Ctx>> signaller = this.runningAction;
        if (signaller != null) {
            signaller.left().cancel();
        }
    }

    public CompletableFuture<Void> getOpFuture() {
        assertOpen();
        if (!this.busyRefCounter.isBusy()) {
            return COMPLETED_VOID_FUTURE;
        }
        CompletableFuture<Void> future = new CompletableFuture<>();
        this.busyRefCounter.addListener(() -> future.complete(null));
        return future;
    }

    public void submitOpListener(Runnable runnable) {
        assertOpen();
        this.busyRefCounter.addListener(runnable);
    }

    public void consolidateMarkDirty(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler) {
        assertOpen();
        this.busyRefCounter.addListenerOnce(() -> this.markDirty(scheduler));
    }

    public Executor getCriticalSectionExecutor() {
        assertOpen();
        return this.criticalSectionExecutor;
    }

    public Scheduler getCriticalSectionScheduler() {
        assertOpen();
        return this.criticalSectionScheduler;
    }

    public void executeCriticalSectionAndBusy(Runnable command) {
        assertOpen();
        this.busyRefCounter().incrementRefCount();
        this.getCriticalSectionExecutor().execute(() -> {
            try {
                command.run();
            } finally {
                this.busyRefCounter().decrementRefCount();
            }
        });
    }

    public void markDirty(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler) {
        assertOpen();
        markDirty0(scheduler);
    }

    public boolean tryMarkDirty(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler) {
        if (!isOpen()) return false;
        markDirty0(scheduler);
        return true;
    }

    private void markDirty0(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler) {
        if (SCHEDULED_DIRTY_UPDATER.compareAndSet(this, 0, 1)) {
            this.criticalSectionExecutor.execute(() -> {
                SCHEDULED_DIRTY_UPDATER.set(this, 0);
                scheduler.tickHolder0(this);
            });
        }
    }

    public boolean setStatus(ItemStatus<K, V, Ctx> status, boolean isCancellation) {
        assertOpen();
        ItemTicket[] ticketsToFire = null;
        CompletableFuture<Void> futureToFire = null;
        ArrayList<CompletableFuture<Void>> obsoleteFutures = null;
        synchronized (this) {
            final ItemStatus<K, V, Ctx> prevStatus = this.getStatus();
            Assertions.assertTrue(status != prevStatus, "duplicate setStatus call");
            final int compare = Integer.compare(status.ordinal(), prevStatus.ordinal());
            if (compare < 0) {
                Assertions.assertTrue(prevStatus.getPrev() == status, "Invalid status downgrade");

                this.status = status;

                final ItemStatus<K, V, Ctx> targetStatus = this.getTargetStatus();
                for (int i = prevStatus.ordinal(); i <= targetStatus.ordinal(); i ++) {
                    this.futures[i] = this.futures[i].isDone() ? new CompletableFuture<>() : this.futures[i];
                }
                obsoleteFutures = detachFutures(Math.max(prevStatus.ordinal(), targetStatus.ordinal() + 1));
            } else if (compare > 0) {
                Assertions.assertTrue(prevStatus.getNext() == status, "Invalid status upgrade");

                this.status = status;
                if (isCancellation) finishAction();

                final CompletableFuture<Void> future = this.futures[status.ordinal()];

                if (!isCancellation) {
                    Assertions.assertTrue(future != UNLOADED_FUTURE);
                    Assertions.assertTrue(!future.isDone());
                }
                futureToFire = future;
                ticketsToFire = this.tickets.takeTicketsToFire(status);
            }
        }
        if (ticketsToFire != null) {
            for (ItemTicket ticket : ticketsToFire) {
                ticket.consumeCallback();
            }
        }
        if (futureToFire != null) {
            futureToFire.complete(null);
        }
        failFutures(obsoleteFutures);
        return true;
    }

    void finishAndFireTicketsUnsafe(ItemStatus<K, V, Ctx> status) {
        ItemTicket[] ticketsToFire;
        synchronized (this) {
            this.finishAction();
            ticketsToFire = this.tickets.takeTicketsToFire(status);
        }
        if (ticketsToFire != null) {
            for (ItemTicket ticket : ticketsToFire) {
                ticket.consumeCallback();
            }
        }
    }

    void flushUnloadedStatus(ItemStatus<K, V, Ctx> currentStatus) {
        ArrayList<CompletableFuture<Void>> futuresToFire;
        if (currentStatus.getNext() == null) {
            return;
        }
        synchronized (this) {
            ItemStatus<K, V, Ctx> targetStatus = this.getTargetStatus();
            if (targetStatus.getNext() == null) {
                return;
            }
            futuresToFire = detachFutures(Math.max(currentStatus.ordinal(), targetStatus.ordinal()) + 1);
        }
        failFutures(futuresToFire);
    }

    private ArrayList<CompletableFuture<Void>> detachFutures(int from) {
        ArrayList<CompletableFuture<Void>> detached = null;
        for (int i = from; i < this.futures.length; i ++) {
            final CompletableFuture<Void> future = this.futures[i];
            if (future == UNLOADED_FUTURE) continue;
            if (detached == null) detached = new ArrayList<>();
            detached.add(future);
            this.futures[i] = UNLOADED_FUTURE;
        }
        return detached;
    }

    private static void failFutures(ArrayList<CompletableFuture<Void>> futures) {
        if (futures == null) return;
        for (int i = 0, size = futures.size(); i < size; i++) {
            futures.get(i).completeExceptionally(UNLOADED_EXCEPTION);
        }
    }

    void validateCompletedFutures(ItemStatus<K, V, Ctx> current) {
        synchronized (this) {
            for (int i = this.unloadedStatus.ordinal() + 1; i <= current.ordinal(); i++) {
                CompletableFuture<Void> future = this.futures[i];
                Assertions.assertTrue(future != UNLOADED_FUTURE, "Future for loaded status cannot be UNLOADED_FUTURE");
                Assertions.assertTrue(future.isDone(), "Future for loaded status must be completed");
            }
        }
    }

    void validateAllFutures() {
        synchronized (this) {
            final int current = this.getStatus().ordinal();
            final int target = this.getTargetStatus().ordinal();
            for (int i = this.unloadedStatus.ordinal() + 1; i < this.futures.length; i++) {
                CompletableFuture<Void> future = this.futures[i];
                if (i <= current) {
                    Assertions.assertTrue(future.isDone(), "Future for loaded status must be completed");
                }
                if (i <= target) {
                    Assertions.assertTrue(future != UNLOADED_FUTURE, "Future for requested status cannot be UNLOADED_FUTURE");
                } else {
                    Assertions.assertTrue(future == UNLOADED_FUTURE, "Future for non-requested status must be UNLOADED_FUTURE");
                }
            }
        }
    }

    void validateRequestedFutures(ItemStatus<K, V, Ctx> current) {
        synchronized (this) {
            for (int i = this.unloadedStatus.ordinal() + 1; i <= current.ordinal(); i++) {
                CompletableFuture<Void> future = this.futures[i];
                Assertions.assertTrue(future != UNLOADED_FUTURE, "Future for requested status cannot be UNLOADED_FUTURE");
            }
        }
    }

    public synchronized void setDependencies(ItemStatus<K, V, Ctx> status, KeyStatusPair<K, V, Ctx>[] dependencies) {
        assertOpen();
        final int ordinal = status.ordinal();
        if (dependencies != null) {
            Assertions.assertTrue(this.requestedDependencies[ordinal] == null, "Duplicate setDependencies call");
            this.requestedDependencies[ordinal] = dependencies;
        } else {
            Assertions.assertTrue(this.requestedDependencies[ordinal] != null, "Duplicate setDependencies call");
            this.requestedDependencies[ordinal] = null;
        }
    }

    public synchronized KeyStatusPair<K, V, Ctx>[] getDependencies(ItemStatus<K, V, Ctx> status) {
        assertOpen();
        return this.requestedDependencies[status.ordinal()];
    }

    public K getKey() {
        return this.key;
    }

    public CompletableFuture<Void> getFutureForStatus(ItemStatus<K, V, Ctx> status) {
        synchronized (this) {
            return this.futures[status.ordinal()].thenApply(Function.identity());
        }
    }

    public CompletableFuture<Void> getFutureForStatus0(ItemStatus<K, V, Ctx> status) {
        synchronized (this) {
            return this.futures[status.ordinal()];
        }
    }
    
    public AtomicReference<V> getItem() {
        return this.item;
    }

    public AtomicReference<UserData> getUserData() {
        return this.userData;
    }

    public int getFlags() {
        return this.flags.get();
    }

    public void setFlag(int flag) {
        assertOpen();
        this.flags.getAndUpdate(operand -> operand | flag);
    }

    public void clearFlag(int flag) {
        assertOpen();
        Assertions.assertTrue((flag & FLAG_REMOVED) == 0, "Cannot clear FLAG_REMOVED");
        this.flags.getAndUpdate(operand -> operand & ~flag);
    }

    void release() {
        assertOpen();
        synchronized (this) {
            this.tickets.assertEmpty();
        }
        setFlag(FLAG_REMOVED);
    }

    private final class DependencyBatch {
        private ItemStatus<K, V, Ctx> owner;
        private final KeyStatusPair<K, V, Ctx>[] pairs;
        private final ItemHolder<K, V, Ctx, UserData>[] holders;
        private int acquired;

        @SuppressWarnings("unchecked")
        private DependencyBatch(ItemStatus<K, V, Ctx> owner, KeyStatusPair<K, V, Ctx>[] pairs) {
            this.owner = owner;
            this.pairs = pairs;
            this.holders = new ItemHolder[pairs.length];
        }

        private void acquire(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler, ItemTicket ticket) {
            int satisfied = 0;
            for (; acquired < pairs.length; acquired++) {
                final var pair = pairs[acquired];
                Assertions.assertTrue(!pair.key().equals(key));
                Assertions.assertTrue(pair.status() != unloadedStatus, "Cannot add ticket to unloaded status");
                ItemHolder<K, V, Ctx, UserData> target;
                Dependent result;
                do {
                    target = scheduler.getOrCreateHolder(pair.key());
                    result = target.addDependent(scheduler, pair.status(), ticket);
                } while (result == Dependent.RELEASED);
                holders[acquired] = target;
                if (result == Dependent.REACHED) satisfied++;
            }
            if (satisfied != 0) ticket.consumeCallbacks(satisfied);
        }

        private void flush(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler) {
            for (int i = 0; i < acquired; i++) {
                holders[i].removeDependent(scheduler, pairs[i].status(), key);
            }
        }
    }

    private void indexActiveBatch() {
        if (batch == null || batch.owner == null) return;
        this.dependencyRefCnts.presize(batch.acquired);
        for (int i = 0; i < batch.acquired; i++) {
            final var pair = batch.pairs[i];
            final var entry = new Dependency<K, V, Ctx, UserData>();
            entry.referenced = entry.placed = 1L << pair.status().ordinal();
            entry.holder = batch.holders[i];
            this.dependencyRefCnts.put(pair.key(), entry);
        }
        batch = null;
    }

    void addDependencyTickets(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler, ItemStatus<K, V, Ctx> status,
                              KeyStatusPair<K, V, Ctx>[] dependencies, ItemTicket ticket) {
        synchronized (this.dependencyRefCnts) {
            if (dependencies.length > 1 && this.batch == null && this.dependencyRefCnts.isEmpty()
                    && status.hasUniqueDependencyKeys()) {
                this.batch = new DependencyBatch(status, dependencies);
                this.batch.acquire(scheduler, ticket);
                return;
            }
            indexActiveBatch();
            this.dependencyRefCnts.presize(dependencies.length);
            final Dependency<K, V, Ctx, UserData>[] entries = new Dependency[dependencies.length];
            this.requestedEntries[status.ordinal()] = entries;
            final var previous = this.lastEntries;
            final boolean sameSize = previous != null && previous.length == entries.length;
            int satisfied = 0;
            for (int i = 0; i < dependencies.length; i++) {
                final KeyStatusPair<K, V, Ctx> pair = dependencies[i];
                Assertions.assertTrue(!pair.key().equals(this.key));
                final var dependency = sameSize && pair.key().equals(previous[i].holder.key)
                        ? previous[i] : this.dependencyRefCnts.computeIfAbsent(pair.key(), this.dependencyCreate);
                if (!this.addReference(scheduler, dependency, pair.key(), pair.status(), ticket)) satisfied++;
                entries[i] = dependency;
            }
            this.lastEntries = entries;
            if (satisfied != 0) ticket.consumeCallbacks(satisfied);
        }
    }

    void addDependencyTicket(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler, K key, ItemStatus<K, V, Ctx> status, ItemTicket ticket) {
        synchronized (this.dependencyRefCnts) {
            indexActiveBatch();
            final var dependency = this.dependencyRefCnts.computeIfAbsent(key, this.dependencyCreate);
            if (this.addReference(scheduler, dependency, key, status, ticket)) {
                dependency.unawaited |= 1L << status.ordinal();
            } else {
                ticket.consumeCallback();
            }
        }
    }

    private boolean addReference(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler, Dependency<K, V, Ctx, UserData> dependency,
                                 K key, ItemStatus<K, V, Ctx> status, ItemTicket ticket) {
        final int ordinal = status.ordinal();
        final long bit = 1L << ordinal;
        final boolean waiting;
        if ((dependency.unawaited & bit) != 0) {
            waiting = dependency.holder.awaitDependency(status, ticket);
        } else {
            waiting = ((dependency.referenced | dependency.placed) & bit) == 0
                    && !((dependency.placed >>> ordinal) != 0 && dependency.holder.hasReached(status))
                    && this.placeTicket(scheduler, dependency, key, status, ticket);
        }
        if ((dependency.referenced & bit) == 0) {
            dependency.referenced |= bit;
        } else {
            if (dependency.extra == null) dependency.extra = new int[this.unloadedStatus.getAllStatuses().length];
            dependency.extra[ordinal]++;
        }
        return waiting;
    }

    private boolean placeTicket(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler, Dependency<K, V, Ctx, UserData> dependency,
                                K key, ItemStatus<K, V, Ctx> status, ItemTicket ticket) {
        Assertions.assertTrue(status != this.unloadedStatus, "Cannot add ticket to unloaded status");
        ItemHolder<K, V, Ctx, UserData> target = dependency.placed != 0 ? dependency.holder : scheduler.getOrCreateHolder(key);
        Dependent result;
        while ((result = target.addDependent(scheduler, status, ticket)) == Dependent.RELEASED) {
            Assertions.assertTrue(dependency.placed == 0);
            target = scheduler.getOrCreateHolder(key);
        }
        dependency.holder = target;
        dependency.placed |= 1L << status.ordinal();
        return result == Dependent.WAITING;
    }

    void removeDependencyTicket(K key, ItemStatus<K, V, Ctx> status) {
        synchronized (this.dependencyRefCnts) {
            this.release(this.dependencyRefCnts.get(key), status);
        }
    }

    void removeDependencyTickets(ItemStatus<K, V, Ctx> status, KeyStatusPair<K, V, Ctx>[] dependencies) {
        synchronized (this.dependencyRefCnts) {
            if (this.batch != null && this.batch.owner == status) {
                this.batch.owner = null;
                this.dependencyDirty = true;
                return;
            }
            final Dependency<K, V, Ctx, UserData>[] entries = this.requestedEntries[status.ordinal()];
            this.requestedEntries[status.ordinal()] = null;
            for (int i = 0; i < dependencies.length; i++) {
                if (entries == null) {
                    this.release(this.dependencyRefCnts.get(dependencies[i].key()), dependencies[i].status());
                } else if (entries[i] != null) {
                    this.release(entries[i], dependencies[i].status());
                }
            }
        }
    }

    private void release(Dependency<K, V, Ctx, UserData> dependency, ItemStatus<K, V, Ctx> status) {
        Assertions.assertTrue(dependency != null);
        final int ordinal = status.ordinal();
        final long bit = 1L << ordinal;
        Assertions.assertTrue((dependency.referenced & bit) != 0);
        if (dependency.extra != null && dependency.extra[ordinal] > 0) {
            dependency.extra[ordinal]--;
        } else {
            dependency.referenced &= ~bit;
            this.dependencyDirty = true;
        }
    }

    void forgetDependencyEntries(ItemStatus<K, V, Ctx> status) {
        synchronized (this.dependencyRefCnts) {
            indexActiveBatch();
            this.requestedEntries[status.ordinal()] = null;
        }
    }

    @SuppressWarnings("unchecked")
    public ItemHolder<K, V, Ctx, UserData>[] getDependencyHolders(ItemStatus<K, V, Ctx> status) {
        synchronized (this.dependencyRefCnts) {
            if (this.batch != null && this.batch.owner == status) return this.batch.holders.clone();
            final Dependency<K, V, Ctx, UserData>[] entries = this.requestedEntries[status.ordinal()];
            if (entries == null) return null;
            final ItemHolder<K, V, Ctx, UserData>[] holders = new ItemHolder[entries.length];
            for (int i = 0; i < entries.length; i++) {
                if (entries[i] != null) holders[i] = entries[i].holder;
            }
            return holders;
        }
    }

    public Object getPinnedDependencyView() {
        synchronized (this.dependencyRefCnts) {
            return this.pinnedDependencyView;
        }
    }

    public void setPinnedDependencyView(Object view) {
        synchronized (this.dependencyRefCnts) {
            this.pinnedDependencyView = view;
        }
    }

    public boolean isDependencyDirty() {
        synchronized (this.dependencyRefCnts) {
            return this.dependencyDirty;
        }
    }

    public boolean holdsDependency() {
        synchronized (this.dependencyRefCnts) {
            if (this.batch != null && this.batch.acquired != 0) return true;
            for (Dependency<K, V, Ctx, UserData> dependency : this.dependencyRefCnts.values()) {
                if (dependency.placed != 0) return true;
            }
            return false;
        }
    }

    void scheduleFlushDependencyCache(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler) {
        this.executeCriticalSectionAndBusy(() -> this.flushDependencyCache0(scheduler));
    }

    private void flushDependencyCache0(StatusAdvancingScheduler<K, V, Ctx, UserData> scheduler) {
        synchronized (this.dependencyRefCnts) {
            if (!dependencyDirty) return;
            this.pinnedDependencyView = null;
            this.lastEntries = null;
            if (this.batch != null && this.batch.owner == null) {
                this.batch.flush(scheduler);
                this.batch = null;
            }
            final ItemStatus<K, V, Ctx>[] allStatuses = this.unloadedStatus.getAllStatuses();
            boolean held = false;
            for (ObjectBidirectionalIterator<Object2ReferenceMap.Entry<K, Dependency<K, V, Ctx, UserData>>> iterator = this.dependencyRefCnts.object2ReferenceEntrySet().fastIterator(); iterator.hasNext(); ) {
                final Object2ReferenceMap.Entry<K, Dependency<K, V, Ctx, UserData>> entry = iterator.next();
                final Dependency<K, V, Ctx, UserData> dependency = entry.getValue();

                final long top = Long.highestOneBit(dependency.referenced);
                if ((top & ~dependency.placed) != 0) {
                    this.placeTicket(scheduler, dependency, entry.getKey(), allStatuses[Long.numberOfTrailingZeros(top)], null);
                }

                for (long bits = dependency.placed & ~dependency.referenced; bits != 0; bits &= bits - 1) {
                    final int ordinal = Long.numberOfTrailingZeros(bits);
                    dependency.placed &= ~(1L << ordinal);
                    dependency.unawaited &= ~(1L << ordinal);
                    dependency.holder.removeDependent(scheduler, allStatuses[ordinal], this.key);
                }
                held |= dependency.placed != 0;
            }
            if (held) {
                this.dependencyRefCnts.values().removeIf(dependency -> dependency.placed == 0);
            } else {
                this.dependencyRefCnts.clear();
            }
            dependencyDirty = false;
        }
    }

    private void assertOpen() {
        Assertions.assertTrue(isOpen());
    }

    public boolean isOpen() {
        return (this.getFlags() & FLAG_REMOVED) == 0;
    }

    private static final class DependencyMap<K, D> extends Object2ReferenceLinkedOpenHashMap<K, D> {
        private void presize(int expected) {
            final int needed = HashCommon.arraySize(expected, this.f);
            if (needed > this.n) this.rehash(needed);
        }

        @Override
        protected void rehash(int newN) {
            if (this.n < newN) {
                super.rehash(newN);
            }
        }
    }

    private static final class Dependency<K, V, Ctx, UserData> {
        private long referenced;
        private int[] extra;
        private long placed;
        private long unawaited;
        private ItemHolder<K, V, Ctx, UserData> holder;
    }
}
