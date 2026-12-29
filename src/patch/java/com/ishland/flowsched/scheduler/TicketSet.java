package com.ishland.flowsched.scheduler;

import com.ishland.flowsched.util.Assertions;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Set;

public class TicketSet<K, V, Ctx> {
    private static final ItemTicket[] EMPTY_TICKETS_ARRAY = new ItemTicket[0];

    private final ItemStatus<K, V, Ctx> initialStatus;
    private final Set<ItemTicket>[] status2Tickets;
    private final int[] status2TicketsSize;
    private final Waiting[] waiting;
    private volatile int targetStatus = 0;

    public TicketSet(ItemStatus<K, V, Ctx> initialStatus, ObjectFactory objectFactory) {
        this.initialStatus = initialStatus;
        this.targetStatus = initialStatus.ordinal();
        ItemStatus<K, V, Ctx>[] allStatuses = initialStatus.getAllStatuses();
        this.status2Tickets = new Set[allStatuses.length];
        this.status2TicketsSize = new int[allStatuses.length];
        this.waiting = new Waiting[allStatuses.length];
        VarHandle.fullFence();
    }

    public boolean checkAdd(ItemStatus<K, V, Ctx> targetStatus, ItemTicket ticket) {
        final boolean added = this.getTicketsForStatus0(targetStatus).add(ticket);
        return added;
    }

    public void addUnchecked(ItemStatus<K, V, Ctx> targetStatus) {
        this.status2TicketsSize[targetStatus.ordinal()] ++;
        if (targetStatus.ordinal() > this.targetStatus) {
            this.targetStatus = targetStatus.ordinal();
        }
    }

    public boolean checkRemove(ItemStatus<K, V, Ctx> targetStatus, ItemTicket ticket) {
        final boolean removed = this.getTicketsForStatus0(targetStatus).remove(ticket);
        return removed;
    }

    public void removeUnchecked(ItemStatus<K, V, Ctx> targetStatus) {
        int updated = --this.status2TicketsSize[targetStatus.ordinal()];
        Assertions.assertTrue(updated >= 0, "Ticket does not exist");
        if (updated == 0) {
            this.waiting[targetStatus.ordinal()] = null;
            this.updateTargetStatus();
        }
    }

    void awaitStatus(ItemStatus<K, V, Ctx> status, ItemTicket ticket) {
        Waiting waiters = this.waiting[status.ordinal()];
        if (waiters == null) {
            waiters = this.waiting[status.ordinal()] = new Waiting();
        }
        waiters.add(ticket);
    }

    boolean replaceWaiting(ItemStatus<K, V, Ctx> status, ItemTicket ticket) {
        Waiting waiters = this.waiting[status.ordinal()];
        if (waiters == null) {
            waiters = this.waiting[status.ordinal()] = new Waiting();
        }
        return waiters.indexed().put(ticket.getSource(), ticket) != ticket;
    }

    void stopWaiting(ItemStatus<K, V, Ctx> status, Object source) {
        final Waiting waiters = this.waiting[status.ordinal()];
        if (waiters != null) {
            waiters.remove(source);
        }
    }

    private void updateTargetStatus() {
        this.targetStatus = this.computeTargetStatusSlow();
    }

    public ItemStatus<K, V, Ctx> getTargetStatus() {
        return this.initialStatus.getAllStatuses()[this.targetStatus];
    }

    public Set<ItemTicket> getTicketsForStatus(ItemStatus<K, V, Ctx> status) {
        return this.getTicketsForStatus0(status);
    }

    ItemTicket[] takeTicketsToFire(ItemStatus<K, V, Ctx> status) {
        final Set<ItemTicket> tickets = this.status2Tickets[status.ordinal()];
        final Waiting waiters = this.waiting[status.ordinal()];
        final Collection<ItemTicket> dependents = waiters == null ? null : waiters.tickets();
        this.waiting[status.ordinal()] = null;

        final int external = tickets == null ? 0 : tickets.size();
        final int size = external + (dependents == null ? 0 : dependents.size());
        if (size == 0) return EMPTY_TICKETS_ARRAY;
        final ItemTicket[] result = new ItemTicket[size];
        int index = 0;
        if (external != 0) {
            for (ItemTicket ticket : tickets) {
                result[index++] = ticket;
            }
        }
        if (dependents != null) {
            for (ItemTicket ticket : dependents) {
                result[index++] = ticket;
            }
        }
        return result;
    }

    void reset() {
        Arrays.fill(this.status2Tickets, null);
        Arrays.fill(this.status2TicketsSize, 0);
        Arrays.fill(this.waiting, null);
        this.targetStatus = this.initialStatus.ordinal();

        VarHandle.fullFence();
    }

    void assertEmpty() {
        for (int size : this.status2TicketsSize) {
            Assertions.assertTrue(size == 0);
        }
    }

    private int computeTargetStatusSlow() {
        for (int i = this.status2Tickets.length - 1; i > 0; i--) {
            if (this.status2TicketsSize[i] > 0) {
                return i;
            }
        }
        return 0;
    }

    private static final class Waiting {
        private ArrayList<ItemTicket> list = new ArrayList<>();
        private Object2ReferenceOpenHashMap<Object, ItemTicket> bySource;

        private void add(ItemTicket ticket) {
            if (this.bySource == null) {
                this.list.add(ticket);
            } else {
                this.index(ticket);
            }
        }

        private void remove(Object source) {
            this.indexed().remove(source);
        }

        private Object2ReferenceOpenHashMap<Object, ItemTicket> indexed() {
            if (this.bySource == null) {
                this.bySource = new Object2ReferenceOpenHashMap<>(this.list.size());
                for (ItemTicket ticket : this.list) {
                    this.index(ticket);
                }
                this.list = null;
            }
            return this.bySource;
        }

        private void index(ItemTicket ticket) {
            Assertions.assertTrue(this.bySource.put(ticket.getSource(), ticket) == null, "Ticket already waiting");
        }

        private Collection<ItemTicket> tickets() {
            return this.bySource == null ? this.list : this.bySource.values();
        }
    }

    private Set<ItemTicket> getTicketsForStatus0(ItemStatus<K, V, Ctx> status) {
        return this.getTicketsForStatus0(status.ordinal());
    }

    private Set<ItemTicket> getTicketsForStatus0(int statusOrdinal) {
        Set<ItemTicket> tickets = this.status2Tickets[statusOrdinal];

        if (tickets == null) {
            tickets = this.status2Tickets[statusOrdinal] = new ObjectOpenHashSet<>(ObjectOpenHashSet.DEFAULT_INITIAL_SIZE, ObjectOpenHashSet.FAST_LOAD_FACTOR);
        }

        return tickets;
    }

}
