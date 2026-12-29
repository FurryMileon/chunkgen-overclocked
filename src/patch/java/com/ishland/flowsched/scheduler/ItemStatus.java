package com.ishland.flowsched.scheduler;

import io.reactivex.rxjava3.core.Completable;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;

public interface ItemStatus<K, V, Ctx> {

    @SuppressWarnings("rawtypes")
    static KeyStatusPair[] EMPTY_DEPENDENCIES = new KeyStatusPair[0];

    default ItemStatus<K, V, Ctx> getPrev() {
        if (this.ordinal() > 0) {
            return getAllStatuses()[this.ordinal() - 1];
        } else {
            return null;
        }
    }

    default ItemStatus<K, V, Ctx> getNext() {
        final ItemStatus<K, V, Ctx>[] allStatuses = getAllStatuses();
        if (this.ordinal() < allStatuses.length - 1) {
            return allStatuses[this.ordinal() + 1];
        } else {
            return null;
        }
    }

    ItemStatus<K, V, Ctx>[] getAllStatuses();

    int ordinal();

    Completable upgradeToThis(Ctx context, Cancellable cancellable);

    Completable postUpgradeToThis(Ctx context);

    Completable preDowngradeFromThis(Ctx context, Cancellable cancellable);

    Completable downgradeFromThis(Ctx context, Cancellable cancellable);

    KeyStatusPair<K, V, Ctx>[] getDependencies(ItemHolder<K, V, Ctx, ?> holder);

    default boolean hasUniqueDependencyKeys() {
        return false;
    }

    default KeyStatusPair<K, V, Ctx>[] getDependenciesToRemove(ItemHolder<K, V, Ctx, ?> holder) {
        final KeyStatusPair<K, V, Ctx>[] curDep = holder.getDependencies(this);
        final KeyStatusPair<K, V, Ctx>[] newDep = this.getDependencies(holder);
        final ObjectOpenHashSet<KeyStatusPair<K, V, Ctx>> toRemove = new ObjectOpenHashSet<>(curDep);
        for (KeyStatusPair<K, V, Ctx> pair : newDep) {
            toRemove.remove(pair);
        }
        return toRemove.toArray(KeyStatusPair[]::new);
    }

    default KeyStatusPair<K, V, Ctx>[] getDependenciesToAdd(ItemHolder<K, V, Ctx, ?> holder) {
        final KeyStatusPair<K, V, Ctx>[] curDep = holder.getDependencies(this);
        final KeyStatusPair<K, V, Ctx>[] newDep = this.getDependencies(holder);
        final ObjectOpenHashSet<KeyStatusPair<K, V, Ctx>> toAdd = new ObjectOpenHashSet<>(newDep);
        for (KeyStatusPair<K, V, Ctx> pair : curDep) {
            toAdd.remove(pair);
        }
        return toAdd.toArray(KeyStatusPair[]::new);
    }

}
