package com.auction.protocol;

import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;

public final class SerializationFilter {
    private static final ObjectInputFilter FILTER = ObjectInputFilter.Config.createFilter(
            "maxdepth=30;maxarray=50000;maxrefs=200000;maxbytes=50000000;"
            + "com.auction.protocol.*;com.auction.model.*;java.time.*;"
            + "java.lang.String;java.lang.Number;java.lang.Boolean;java.lang.Byte;"
            + "java.lang.Short;java.lang.Integer;java.lang.Long;java.lang.Float;"
            + "java.lang.Double;java.lang.Character;java.lang.Enum;java.lang.Object;"
            + "java.math.BigDecimal;java.math.BigInteger;"
            + "java.util.ArrayList;java.util.LinkedList;java.util.Arrays$ArrayList;"
            + "java.util.HashMap;java.util.LinkedHashMap;java.util.HashSet;"
            + "java.util.LinkedHashSet;java.util.UUID;java.util.CollSer;"
            // ObjectInputStream also filters the collections returned by CollSer.readResolve().
            + "java.util.ImmutableCollections$List12;java.util.ImmutableCollections$ListN;"
            + "java.util.ImmutableCollections$Set12;java.util.ImmutableCollections$SetN;"
            + "java.util.ImmutableCollections$Map1;java.util.ImmutableCollections$MapN;"
            + "java.util.Collections$UnmodifiableCollection;java.util.Collections$UnmodifiableList;"
            + "java.util.Collections$UnmodifiableRandomAccessList;"
            + "java.util.Collections$UnmodifiableSet;java.util.Collections$UnmodifiableMap;"
            + "java.util.Collections$EmptyList;java.util.Collections$EmptySet;"
            + "java.util.Collections$EmptyMap;java.util.Collections$SingletonList;"
            + "java.util.Collections$SingletonSet;java.util.Collections$SingletonMap;"
            + "java.util.concurrent.CopyOnWriteArrayList;java.util.concurrent.ConcurrentHashMap;"
            + "java.util.concurrent.ConcurrentHashMap$Segment;"
            + "java.util.concurrent.locks.ReentrantLock;"
            + "java.util.concurrent.locks.ReentrantLock$Sync;"
            + "java.util.concurrent.locks.ReentrantLock$NonfairSync;"
            + "java.util.concurrent.locks.AbstractQueuedSynchronizer;"
            + "java.util.concurrent.locks.AbstractOwnableSynchronizer;!*");

    private SerializationFilter() {}

    public static ObjectInputFilter filter() {
        return FILTER;
    }

    public static void apply(ObjectInputStream in) {
        in.setObjectInputFilter(filter());
    }
}
