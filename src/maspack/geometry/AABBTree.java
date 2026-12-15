/**
 * Copyright (c) 2014, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.ArrayList;
import java.util.Arrays;

import maspack.concurrency.ParallelLoop;
import maspack.matrix.Point3d;
import maspack.matrix.Vector3d;

public class AABBTree extends BVTree {

   
   protected AABB myRoot;

   public AABB getRoot() {
      return myRoot;
   }

   public AABBTree () {
   }

   public AABBTree (MeshBase mesh, int maxLeafElems, double margin) {
      setMaxLeafElementsForMesh (mesh, maxLeafElems);
      setMarginForMesh (mesh, margin);
      build (mesh);
      numberNodes (myRoot, 0);
   }
   
   public AABBTree (MeshBase mesh, int maxLeafElems) {
      this (mesh, maxLeafElems, -1);
   }
   
   public AABBTree (MeshBase mesh) {
      this (mesh, 2, -1);
   }
  
   // Build workspace, valid only during build(). Element data is stored
   // in flat arrays indexed by element number; myIdxs is a permutation of
   // element numbers that is partitioned in place as the tree is built,
   // so that each node corresponds to a contiguous range [lo,hi).
   private Boundable[] myElems;
   private double[] myCents;   // element centroids, 3 per element
   private double[] myBounds;  // element bounds (min, max), 6 per element
   private int[] myIdxs;       // element permutation
   private int[] myTmpIdxs;    // workspace for stable partitioning
   private int myNumLeaves;    // number of leaves created so far

   // Update data, set by build(). update() first computes element bounds
   // in element order (which is usually more cache-friendly than visiting
   // elements leaf by leaf), and then sets each leaf from these.
   private Boundable[] myUpdateElems; // elements, in their original order
   private int[] myUpdateIdxs;        // element indices, in leaf order
   private AABB[] myLeaves;           // leaves, in creation order
   private int[] myLeafStarts;        // start of each leaf in myUpdateIdxs
   private double[] myUpdateBounds;   // element bounds workspace
   private AABB[] mySubtrees;         // subtrees for parallel merging

   // Trees with at least this many elements are updated in parallel
   private static int myParallelUpdateThreshold = 20000;

   // Depth at which the tree is divided into subtrees for parallel merging
   private static final int PARALLEL_MERGE_DEPTH = 6;

   // Minimum number of elements or leaves per parallel chunk
   private static final int PARALLEL_MIN_CHUNK = 2000;

   /**
    * Queries the minimum number of elements for which {@link #update} is
    * performed in parallel.
    *
    * @return parallel update threshold
    * @see #setParallelUpdateThreshold
    */
   public static int getParallelUpdateThreshold() {
      return myParallelUpdateThreshold;
   }

   /**
    * Sets the minimum number of elements for which {@link #update} is
    * performed in parallel, using {@link ParallelLoop}. Parallel updates
    * give the same results as serial ones. Updates are memory bound, so the
    * speedup is limited (around 3 to 5 times for 30K or more elements).
    * The default value is 20000. A value of {@code Integer.MAX_VALUE}
    * disables parallel updates.
    *
    * @param num parallel update threshold
    */
   public static void setParallelUpdateThreshold (int num) {
      myParallelUpdateThreshold = num;
   }

   /**
    * Recursively builds the node for elements myIdxs[lo,hi). Splitting
    * uses the mean centroid along the longest axis of the centroid bounds,
    * with a stable partition so that element order within each node is
    * deterministic. Node bounds are computed from the element bounds at
    * leaves and merged from the children otherwise.
    */
   private AABB buildNode (int lo, int hi) {
      AABB node = new AABB();
      int nelems = hi-lo;
      if (nelems > myMaxLeafElements) {
         int mid = splitRange (lo, hi);
         if (mid > lo && mid < hi) {
            AABB left = buildNode (lo, mid);
            AABB right = buildNode (mid, hi);
            node.addChild (left);
            node.addChild (right);
            // children bounds already include the margin
            Point3d min = node.myMin;
            Point3d max = node.myMax;
            min.x = Math.min (left.myMin.x, right.myMin.x);
            min.y = Math.min (left.myMin.y, right.myMin.y);
            min.z = Math.min (left.myMin.z, right.myMin.z);
            max.x = Math.max (left.myMax.x, right.myMax.x);
            max.y = Math.max (left.myMax.y, right.myMax.y);
            max.z = Math.max (left.myMax.z, right.myMax.z);
            return node;
         }
      }
      setLeaf (node, lo, hi);
      return node;
   }

   /**
    * Partitions myIdxs[lo,hi) and returns the start index of the right
    * half. A return value of lo or hi indicates that no split is possible.
    */
   private int splitRange (int lo, int hi) {
      double[] cents = myCents;
      int[] idxs = myIdxs;
      double minx = INF, miny = INF, minz = INF;
      double maxx = -INF, maxy = -INF, maxz = -INF;
      double sumx = 0, sumy = 0, sumz = 0;
      for (int i=lo; i<hi; i++) {
         int k = 3*idxs[i];
         double x = cents[k], y = cents[k+1], z = cents[k+2];
         if (x < minx) minx = x;
         if (x > maxx) maxx = x;
         if (y < miny) miny = y;
         if (y > maxy) maxy = y;
         if (z < minz) minz = z;
         if (z > maxz) maxz = z;
         sumx += x;
         sumy += y;
         sumz += z;
      }
      // pick longest axis, favoring lower indices on ties
      double dx = maxx-minx, dy = maxy-miny, dz = maxz-minz;
      int axis;
      double sum;
      if (dx >= dy && dx >= dz) {
         axis = 0;
         sum = sumx;
      }
      else if (dy >= dz) {
         axis = 1;
         sum = sumy;
      }
      else {
         axis = 2;
         sum = sumz;
      }
      double center = sum*(1/(double)(hi-lo));

      // stable partition: left elements compacted in place, right
      // elements buffered and then copied back after them
      int[] tmp = myTmpIdxs;
      int numLeft = lo;
      int numRight = 0;
      for (int i=lo; i<hi; i++) {
         // branch-free, since the comparison is unpredictable: write e to
         // both destinations, and advance only the one it belongs to
         int e = idxs[i];
         int left = (cents[3*e+axis] <= center) ? 1 : 0;
         idxs[numLeft] = e;
         tmp[numRight] = e;
         numLeft += left;
         numRight += 1-left;
      }
      System.arraycopy (tmp, 0, idxs, numLeft, numRight);
      // just in case: only can happen if all centroids equal the center
      if (numRight == 0) {
         numLeft--;
      }
      return numLeft;
   }

   private void setLeaf (AABB node, int lo, int hi) {
      myLeaves[myNumLeaves] = node;
      myLeafStarts[myNumLeaves] = lo;
      myNumLeaves++;
      double[] bnds = myBounds;
      double minx = INF, miny = INF, minz = INF;
      double maxx = -INF, maxy = -INF, maxz = -INF;
      Boundable[] elems = new Boundable[hi-lo];
      for (int i=lo; i<hi; i++) {
         int e = myIdxs[i];
         int k = 6*e;
         if (bnds[k  ] < minx) minx = bnds[k  ];
         if (bnds[k+1] < miny) miny = bnds[k+1];
         if (bnds[k+2] < minz) minz = bnds[k+2];
         if (bnds[k+3] > maxx) maxx = bnds[k+3];
         if (bnds[k+4] > maxy) maxy = bnds[k+4];
         if (bnds[k+5] > maxz) maxz = bnds[k+5];
         elems[i-lo] = myElems[e];
      }
      double m = myMargin;
      node.myMin.set (minx-m, miny-m, minz-m);
      node.myMax.set (maxx+m, maxy+m, maxz+m);
      node.setElements (elems);
   }

   public void build (Boundable[] elements, int nelems) {
      myRoot = null;
      myLeaves = null;
      myElems = elements;
      myCents = new double[3*nelems];
      myBounds = new double[6*nelems];
      myIdxs = new int[nelems];
      myTmpIdxs = new int[nelems];
      // there are at most max(nelems,1) leaves
      myLeaves = new AABB[Math.max(nelems,1)];
      myLeafStarts = new int[Math.max(nelems,1)+1];
      myNumLeaves = 0;
      myUpdateBounds = null;
      mySubtrees = null;
      Vector3d cent = new Vector3d();
      Vector3d min = new Vector3d();
      Vector3d max = new Vector3d();
      for (int i=0; i<nelems; i++) {
         Boundable elem = elements[i];
         elem.computeCentroid (cent);
         myCents[3*i  ] = cent.x;
         myCents[3*i+1] = cent.y;
         myCents[3*i+2] = cent.z;
         min.set ( INF,  INF,  INF);
         max.set (-INF, -INF, -INF);
         elem.updateBounds (min, max);
         myBounds[6*i  ] = min.x;
         myBounds[6*i+1] = min.y;
         myBounds[6*i+2] = min.z;
         myBounds[6*i+3] = max.x;
         myBounds[6*i+4] = max.y;
         myBounds[6*i+5] = max.z;
         myIdxs[i] = i;
      }
      try {
         if (nelems == 0) {
            // preserve previous behavior: empty root with infinite bounds
            myRoot = new AABB();
            myRoot.myMin.set ( INF,  INF,  INF);
            myRoot.myMax.set (-INF, -INF, -INF);
            myRoot.myMax.add ( myMargin,  myMargin,  myMargin);
            myRoot.myMin.add (-myMargin, -myMargin, -myMargin);
            myRoot.setElements (new Boundable[0]);
            myLeaves[myNumLeaves++] = myRoot;
         }
         else {
            myRoot = buildNode (0, nelems);
         }
      }
      finally {
         if (myRoot != null) {
            myUpdateElems = Arrays.copyOf (elements, nelems);
            myUpdateIdxs = myIdxs;
            myLeaves = Arrays.copyOf (myLeaves, myNumLeaves);
            myLeafStarts = Arrays.copyOf (myLeafStarts, myNumLeaves+1);
            myLeafStarts[myNumLeaves] = nelems;
         }
         myElems = null;
         myCents = null;
         myBounds = null;
         myIdxs = null;
         myTmpIdxs = null;
      }
   }

   /**
    * Recursively updates the bounds of a node. Leaf bounds are recomputed
    * from their elements; internal node bounds are the union of their
    * children's bounds (which already include the margin). Used only for
    * trees whose structure was not created by {@link #build}.
    */
   protected void updateRecursively (AABB node) {
      if (node.isLeaf()) {
         node.update (myMargin);
      }
      else {
         AABB child = (AABB)node.myFirstChild;
         updateRecursively (child);
         node.set (child, 0);
         child = (AABB)child.getNext();
         while (child != null) {
            updateRecursively (child);
            node.updateForAABB (child, 0);
            child = (AABB)child.getNext();
         }
      }
   }

   /**
    * Sets the bounds of an internal node to the union of the bounds of its
    * children.
    */
   private void setBoundsFromChildren (AABB node) {
      AABB left = (AABB)node.myFirstChild;
      AABB right = (AABB)left.myNext;
      if (right != null && right.myNext == null) {
         // binary node: the usual case. Math.min/max are faster here than
         // conditionals.
         node.myMin.set (
            Math.min (left.myMin.x, right.myMin.x),
            Math.min (left.myMin.y, right.myMin.y),
            Math.min (left.myMin.z, right.myMin.z));
         node.myMax.set (
            Math.max (left.myMax.x, right.myMax.x),
            Math.max (left.myMax.y, right.myMax.y),
            Math.max (left.myMax.z, right.myMax.z));
      }
      else {
         node.set (left, 0);
         for (AABB child=right; child != null; child=(AABB)child.myNext) {
            node.updateForAABB (child, 0);
         }
      }
   }

   /**
    * Sets the bounds of each internal node in a subtree to the union of the
    * bounds of its children.
    */
   private void mergeChildBounds (AABB node) {
      if (node.myFirstChild != null) {
         AABB child = (AABB)node.myFirstChild;
         for ( ; child != null; child=(AABB)child.myNext) {
            mergeChildBounds (child);
         }
         setBoundsFromChildren (node);
      }
   }

   /**
    * Updates the bounds of elements [lo,hi), in element order, storing
    * them in myUpdateBounds.
    */
   private void updateElementBounds (int lo, int hi) {
      Boundable[] elems = myUpdateElems;
      double[] bnds = myUpdateBounds;
      Vector3d min = new Vector3d();
      Vector3d max = new Vector3d();
      for (int i=lo; i<hi; i++) {
         min.set ( INF,  INF,  INF);
         max.set (-INF, -INF, -INF);
         elems[i].updateBounds (min, max);
         int k = 6*i;
         bnds[k  ] = min.x;
         bnds[k+1] = min.y;
         bnds[k+2] = min.z;
         bnds[k+3] = max.x;
         bnds[k+4] = max.y;
         bnds[k+5] = max.z;
      }
   }

   /**
    * Updates the bounds of leaves [lo,hi) from the element bounds stored
    * in myUpdateBounds.
    */
   private void updateLeafBounds (int lo, int hi) {
      int[] idxs = myUpdateIdxs;
      double[] bnds = myUpdateBounds;
      double m = myMargin;
      for (int l=lo; l<hi; l++) {
         double minx = INF, miny = INF, minz = INF;
         double maxx = -INF, maxy = -INF, maxz = -INF;
         for (int i=myLeafStarts[l]; i<myLeafStarts[l+1]; i++) {
            int k = 6*idxs[i];
            if (bnds[k  ] < minx) minx = bnds[k  ];
            if (bnds[k+1] < miny) miny = bnds[k+1];
            if (bnds[k+2] < minz) minz = bnds[k+2];
            if (bnds[k+3] > maxx) maxx = bnds[k+3];
            if (bnds[k+4] > maxy) maxy = bnds[k+4];
            if (bnds[k+5] > maxz) maxz = bnds[k+5];
         }
         AABB leaf = myLeaves[l];
         leaf.myMin.set (minx-m, miny-m, minz-m);
         leaf.myMax.set (maxx+m, maxy+m, maxz+m);
      }
   }

   /**
    * Collects the nodes at depth PARALLEL_MERGE_DEPTH, together with any
    * shallower leaves.
    */
   private void collectSubtrees (AABB node, int depth, ArrayList<AABB> list) {
      if (depth == PARALLEL_MERGE_DEPTH || node.myFirstChild == null) {
         list.add (node);
      }
      else {
         AABB child = (AABB)node.myFirstChild;
         for ( ; child != null; child=(AABB)child.myNext) {
            collectSubtrees (child, depth+1, list);
         }
      }
   }

   /**
    * Merges child bounds for nodes above depth PARALLEL_MERGE_DEPTH,
    * assuming the subtrees at that depth have already been merged.
    */
   private void mergeTopChildBounds (AABB node, int depth) {
      if (depth == PARALLEL_MERGE_DEPTH || node.myFirstChild == null) {
         return;
      }
      AABB child = (AABB)node.myFirstChild;
      for ( ; child != null; child=(AABB)child.myNext) {
         mergeTopChildBounds (child, depth+1);
      }
      setBoundsFromChildren (node);
   }

   private void updateParallel () {
      if (mySubtrees == null) {
         ArrayList<AABB> list = new ArrayList<>();
         collectSubtrees (myRoot, 0, list);
         mySubtrees = list.toArray (new AABB[0]);
      }
      ParallelLoop.forRange (
         myUpdateElems.length, PARALLEL_MIN_CHUNK,
         (lo, hi) -> updateElementBounds (lo, hi));
      ParallelLoop.forRange (
         myLeaves.length, PARALLEL_MIN_CHUNK,
         (lo, hi) -> updateLeafBounds (lo, hi));
      ParallelLoop.forRange (
         mySubtrees.length, 1, (lo, hi) -> {
            for (int i=lo; i<hi; i++) {
               mergeChildBounds (mySubtrees[i]);
            }
         });
      mergeTopChildBounds (myRoot, 0);
   }

   /**
    * {@inheritDoc}
    *
    * <p>Trees with at least {@link #getParallelUpdateThreshold} elements
    * are updated in parallel.
    */
   public void update() {
      if (myRoot == null) {
         return;
      }
      if (myLeaves != null) {
         int nelems = myUpdateElems.length;
         if (myUpdateBounds == null) {
            myUpdateBounds = new double[6*nelems];
         }
         if (nelems >= myParallelUpdateThreshold &&
             ParallelLoop.getNumThreads() > 1) {
            updateParallel();
         }
         else {
            updateElementBounds (0, nelems);
            updateLeafBounds (0, myLeaves.length);
            mergeChildBounds (myRoot);
         }
      }
      else {
         updateRecursively (myRoot);
      }
   }

   /**
    * {@inheritDoc}
    */
   public BVTree.Type getType() {
      return BVTree.Type.AABB;
   }

}
