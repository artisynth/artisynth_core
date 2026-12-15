/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.util;

/**
 * Weighted union-find over the integers {@code 0 ... size-1}. Each element
 * {@code i} has an unknown integer value, and constraints of the form
 * {@code value(j) - value(i) = d} are added by {@link #union}. The structure
 * keeps, for each element, its offset relative to the root of its set, so
 * that relative values within a set are known and inconsistent constraints
 * are detected. With all offsets 0 it is an ordinary union-find.
 */
public class IntUnionFind {

   private int[] myParent;
   private int[] myOffset;  // value(i) - value(parent(i))
   private int[] myRank;

   /**
    * Creates a union-find with {@code size} singleton sets.
    *
    * @param size number of elements
    */
   public IntUnionFind (int size) {
      myParent = new int[size];
      myOffset = new int[size];
      myRank = new int[size];
      for (int i=0; i<size; i++) {
         myParent[i] = i;
      }
   }

   /**
    * Returns the number of elements.
    *
    * @return number of elements
    */
   public int size() {
      return myParent.length;
   }

   /**
    * Returns the root of the set containing {@code i}, compressing the path
    * to it.
    *
    * @param i element
    * @return root of the set containing {@code i}
    */
   public int find (int i) {
      int root = i;
      int off = 0;
      while (myParent[root] != root) {
         off += myOffset[root];
         root = myParent[root];
      }
      // compress: off is value(i) - value(root); update each node on the
      // path to point directly at the root
      int j = i;
      while (myParent[j] != root && j != root) {
         int next = myParent[j];
         int noff = off - myOffset[j];
         myParent[j] = root;
         myOffset[j] = off;
         off = noff;
         j = next;
      }
      return root;
   }

   /**
    * Returns {@code value(i) - value(root of i)}.
    *
    * @param i element
    * @return offset of {@code i} relative to its root
    */
   public int offset (int i) {
      find (i);
      return myParent[i] == i ? 0 : myOffset[i];
   }

   /**
    * Adds the constraint {@code value(j) - value(i) = d}. Returns {@code
    * false} if this conflicts with existing constraints, in which case the
    * sets are left unchanged.
    *
    * @param i first element
    * @param j second element
    * @param d required value of {@code value(j) - value(i)}
    * @return {@code false} if the constraint is inconsistent
    */
   public boolean union (int i, int j, int d) {
      int ri = find (i);
      int rj = find (j);
      int oi = (myParent[i] == i ? 0 : myOffset[i]); // value(i) - value(ri)
      int oj = (myParent[j] == j ? 0 : myOffset[j]); // value(j) - value(rj)
      if (ri == rj) {
         return oj - oi == d;
      }
      // value(rj) - value(ri) = d + oi - oj
      int drr = d + oi - oj;
      if (myRank[ri] < myRank[rj]) {
         myParent[ri] = rj;
         myOffset[ri] = -drr;
      }
      else {
         myParent[rj] = ri;
         myOffset[rj] = drr;
         if (myRank[ri] == myRank[rj]) {
            myRank[ri]++;
         }
      }
      return true;
   }

   /**
    * Returns {@code true} if {@code i} and {@code j} are in the same set.
    *
    * @param i first element
    * @param j second element
    * @return {@code true} if {@code i} and {@code j} are connected
    */
   public boolean connected (int i, int j) {
      return find (i) == find (j);
   }
}
