package permissionguard;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;

/** A concurrent map that compares keys by identity and does not keep them alive. */
final class WeakIdentityMap<V> {

    private final ConcurrentHashMap<Object, V> map = new ConcurrentHashMap<>();
    private final ReferenceQueue<Object> collected = new ReferenceQueue<>();

    void put(Object key, V value) {
        removeCollected();
        map.put(new WeakKey(key, collected), value);
    }

    V get(Object key) {
        if (map.isEmpty()) {
            return null;
        }
        removeCollected();
        return map.get(new Lookup(key));
    }

    private void removeCollected() {
        for (Object key = collected.poll(); key != null; key = collected.poll()) {
            map.remove(key);
        }
    }

    /** The stored key. Equal only to itself, so it can still be removed once the key is collected. */
    private static final class WeakKey extends WeakReference<Object> {

        private final int hash;

        WeakKey(Object key, ReferenceQueue<Object> queue) {
            super(key, queue);
            hash = System.identityHashCode(key);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private record Lookup(Object key) {

        @Override
        public int hashCode() {
            return System.identityHashCode(key);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof WeakKey weak && weak.get() == key;
        }
    }
}
