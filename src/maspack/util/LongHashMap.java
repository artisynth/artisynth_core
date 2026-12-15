/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.util;

import java.util.Arrays;

/**
 * Hash map with primitive {@code long} keys, implemented using open
 * addressing with linear probing. Avoids the boxing overhead of {@code
 * HashMap<Long,V>}. Values may not be {@code null}.
 */
public class LongHashMap<V> {

   private static final int MIN_CAPACITY = 16;

   private long[] myKeys;
   private Object[] myVals;     // null indicates an empty slot
   private int mySize;
   private int myMask;
   private int myMaxFill;

   /**
    * Creates an empty map.
    */
   public LongHashMap() {
      this (MIN_CAPACITY);
   }

   /**
    * Creates an empty map able to hold {@code expected} entries before
    * resizing.
    */
   public LongHashMap (int expected) {
      allocate (capacityFor (expected));
   }

   static int capacityFor (int expected) {
      int cap = MIN_CAPACITY;
      while (cap < 2*expected) {
         cap <<= 1;
      }
      return cap;
   }

   private void allocate (int cap) {
      myKeys = new long[cap];
      myVals = new Object[cap];
      myMask = cap-1;
      myMaxFill = cap/2;
   }

   /**
    * Murmur3 64-bit finalizer.
    */
   static int hash (long key) {
      key ^= key >>> 33;
      key *= 0xff51afd7ed558ccdL;
      key ^= key >>> 33;
      key *= 0xc4ceb9fe1a85ec53L;
      key ^= key >>> 33;
      return (int)key;
   }

   private int find (long key) {
      int i = hash(key) & myMask;
      while (myVals[i] != null) {
         if (myKeys[i] == key) {
            return i;
         }
         i = (i+1) & myMask;
      }
      return -1;
   }

   /**
    * Returns the value for {@code key}, or {@code null} if there is none.
    */
   @SuppressWarnings("unchecked")
   public V get (long key) {
      int i = find (key);
      return i == -1 ? null : (V)myVals[i];
   }

   /**
    * Returns true if this map contains {@code key}.
    */
   public boolean containsKey (long key) {
      return find (key) != -1;
   }

   /**
    * Associates {@code val} with {@code key}, returning the previous value
    * or {@code null} if there was none.
    */
   @SuppressWarnings("unchecked")
   public V put (long key, V val) {
      if (val == null) {
         throw new IllegalArgumentException ("null values not supported");
      }
      int i = hash(key) & myMask;
      while (myVals[i] != null) {
         if (myKeys[i] == key) {
            V old = (V)myVals[i];
            myVals[i] = val;
            return old;
         }
         i = (i+1) & myMask;
      }
      myKeys[i] = key;
      myVals[i] = val;
      if (++mySize > myMaxFill) {
         rehash (2*myKeys.length);
      }
      return null;
   }

   /**
    * Removes the entry for {@code key}, returning its value or {@code null}
    * if there was none.
    */
   @SuppressWarnings("unchecked")
   public V remove (long key) {
      int i = find (key);
      if (i == -1) {
         return null;
      }
      V old = (V)myVals[i];
      // backward-shift deletion
      int j = i;
      while (true) {
         j = (j+1) & myMask;
         if (myVals[j] == null) {
            break;
         }
         int h = hash(myKeys[j]) & myMask;
         // move entry j into the hole at i unless its home lies in (i,j]
         if (i <= j ? (i < h && h <= j) : (i < h || h <= j)) {
            continue;
         }
         myKeys[i] = myKeys[j];
         myVals[i] = myVals[j];
         i = j;
      }
      myVals[i] = null;
      mySize--;
      return old;
   }

   private void rehash (int cap) {
      long[] keys = myKeys;
      Object[] vals = myVals;
      allocate (cap);
      for (int k=0; k<keys.length; k++) {
         if (vals[k] != null) {
            int i = hash(keys[k]) & myMask;
            while (myVals[i] != null) {
               i = (i+1) & myMask;
            }
            myKeys[i] = keys[k];
            myVals[i] = vals[k];
         }
      }
   }

   /**
    * Returns the number of entries.
    */
   public int size() {
      return mySize;
   }

   /**
    * Returns true if this map has no entries.
    */
   public boolean isEmpty() {
      return mySize == 0;
   }

   /**
    * Removes all entries.
    */
   public void clear() {
      Arrays.fill (myVals, null);
      mySize = 0;
   }

   /**
    * Returns the keys of this map, in no particular order.
    */
   public long[] keys() {
      long[] keys = new long[mySize];
      int n = 0;
      for (int k=0; k<myKeys.length; k++) {
         if (myVals[k] != null) {
            keys[n++] = myKeys[k];
         }
      }
      return keys;
   }
}
