/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.util;

import java.util.Arrays;

/**
 * Hash set of primitive {@code long} values, implemented using open
 * addressing with linear probing. Avoids the boxing overhead of {@code
 * HashSet<Long>}.
 */
public class LongHashSet {

   private long[] myKeys;
   private boolean[] myUsed;
   private int mySize;
   private int myMask;
   private int myMaxFill;

   /**
    * Creates an empty set.
    */
   public LongHashSet() {
      this (0);
   }

   /**
    * Creates an empty set able to hold {@code expected} values before
    * resizing.
    */
   public LongHashSet (int expected) {
      allocate (LongHashMap.capacityFor (expected));
   }

   private void allocate (int cap) {
      myKeys = new long[cap];
      myUsed = new boolean[cap];
      myMask = cap-1;
      myMaxFill = cap/2;
   }

   private int find (long key) {
      int i = LongHashMap.hash(key) & myMask;
      while (myUsed[i]) {
         if (myKeys[i] == key) {
            return i;
         }
         i = (i+1) & myMask;
      }
      return -1;
   }

   /**
    * Returns true if this set contains {@code key}.
    */
   public boolean contains (long key) {
      return find (key) != -1;
   }

   /**
    * Adds {@code key} to this set, returning true if it was not already
    * present.
    */
   public boolean add (long key) {
      int i = LongHashMap.hash(key) & myMask;
      while (myUsed[i]) {
         if (myKeys[i] == key) {
            return false;
         }
         i = (i+1) & myMask;
      }
      myKeys[i] = key;
      myUsed[i] = true;
      if (++mySize > myMaxFill) {
         rehash (2*myKeys.length);
      }
      return true;
   }

   /**
    * Removes {@code key} from this set, returning true if it was present.
    */
   public boolean remove (long key) {
      int i = find (key);
      if (i == -1) {
         return false;
      }
      // backward-shift deletion
      int j = i;
      while (true) {
         j = (j+1) & myMask;
         if (!myUsed[j]) {
            break;
         }
         int h = LongHashMap.hash(myKeys[j]) & myMask;
         // move entry j into the hole at i unless its home lies in (i,j]
         if (i <= j ? (i < h && h <= j) : (i < h || h <= j)) {
            continue;
         }
         myKeys[i] = myKeys[j];
         i = j;
      }
      myUsed[i] = false;
      mySize--;
      return true;
   }

   private void rehash (int cap) {
      long[] keys = myKeys;
      boolean[] used = myUsed;
      allocate (cap);
      for (int k=0; k<keys.length; k++) {
         if (used[k]) {
            int i = LongHashMap.hash(keys[k]) & myMask;
            while (myUsed[i]) {
               i = (i+1) & myMask;
            }
            myKeys[i] = keys[k];
            myUsed[i] = true;
         }
      }
   }

   /**
    * Returns the number of values in this set.
    */
   public int size() {
      return mySize;
   }

   /**
    * Returns true if this set is empty.
    */
   public boolean isEmpty() {
      return mySize == 0;
   }

   /**
    * Removes all values.
    */
   public void clear() {
      Arrays.fill (myUsed, false);
      mySize = 0;
   }

   /**
    * Returns the values of this set, in no particular order.
    */
   public long[] toArray() {
      long[] vals = new long[mySize];
      int n = 0;
      for (int k=0; k<myKeys.length; k++) {
         if (myUsed[k]) {
            vals[n++] = myKeys[k];
         }
      }
      return vals;
   }
}
