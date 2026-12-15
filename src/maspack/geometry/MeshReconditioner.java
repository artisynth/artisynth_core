/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;

import maspack.matrix.Point3d;
import maspack.matrix.Vector3d;
import maspack.collision.CsgProfiler;

/**
 * Removes ill-conditioned triangles from a triangular mesh, at the expense of
 * a small, bounded deviation from the original geometry. This is intended for
 * cleaning up meshes produced by operations such as CSG, which can generate
 * "needles" (triangles with a very short edge) and "caps" (triangles with a
 * vertex lying very close to the opposite edge). If such meshes are used as
 * inputs to further operations, the degeneracies can accumulate and cause
 * those operations to fail.
 *
 * <p>A triangle is considered ill-conditioned if its smallest altitude is
 * less than a tolerance given by {@link #setMinAltitude}. Ill-conditioned
 * triangles are removed using two local operations:
 *
 * <ul>
 * <li>Edge collapse, in which one vertex of an edge is merged into the
 * other. The surviving vertex keeps its position, so no new vertex positions
 * are introduced.
 * <li>Edge flip, in which the edge shared by two triangles is replaced by the
 * edge joining their opposite vertices. This changes only connectivity.
 * <li>Pinch, in which two triangles sharing an edge are removed by merging
 * their opposite vertices. This is equivalent to an edge flip followed by an
 * edge collapse, and removes pairs of back-to-back "caps" that arise when
 * (nearly) coincident vertices lie on opposite sides of a sharp edge.
 * </ul>
 *
 * Because no new vertex positions are created, exact geometric
 * relationships among the remaining vertices, such as coplanarity, are
 * preserved.
 *
 * <p>Each operation is accepted only if it (a) preserves the mesh topology,
 * (b) does not flip or fold any affected triangle, (c) moves the surface by
 * no more than a deviation tolerance given by {@link #setMaxDeviation}, and
 * (d) strictly reduces the number of ill-conditioned triangles among those
 * affected. The last condition guarantees termination. Vertices adjacent to
 * non-manifold edges or with non-manifold neighborhoods are left untouched,
 * as are boundary vertices unless the operation slides them along the
 * boundary. Self-intersections that might be caused by an operation are
 * not checked for; however, since operations move the surface by at most the
 * deviation tolerance, these can only occur where the mesh already comes
 * within that distance of itself.
 *
 * <p>The mesh is processed in its local coordinate frame, and if any
 * operations are performed, its vertices and faces are rebuilt.
 */
public class MeshReconditioner {

   private double myMinAltitude = 0;
   private double myMaxDeviation = -1;
   private double myMinNormalCos = 0;
   private boolean myCancelSheets = false;
   private int[] myStamps;          // per-vertex stamps for neighbor tests
   private int myStampVal;
   private boolean mySimplifyMarked = false;
   private int myNumSheetClusters;

   // statistics from the most recent call to recondition()
   private int myNumCollapses;
   private int myNumFlips;
   private int myNumPinches;
   private int myNumSimplified;
   private int myNumRemainingBad;

   // working data
   private Point3d[] myPos;
   private int[][] myTris;          // null if a triangle has been removed
   private IntList[] myVtxTris;      // triangles containing each vertex
   private boolean[] myLocked;
   private boolean[] myInQueue;
   private ArrayDeque<Integer> myQueue;

   /**
    * Creates a new MeshReconditioner. The minimum altitude must be set using
    * {@link #setMinAltitude} before it will do anything.
    */
   public MeshReconditioner() {
   }

   /**
    * Creates a new MeshReconditioner with a specified minimum altitude.
    * The maximum deviation is set to the same value.
    *
    * @param minAlt minimum triangle altitude
    */
   public MeshReconditioner (double minAlt) {
      setMinAltitude (minAlt);
   }

   /**
    * Sets the minimum altitude. Triangles whose smallest altitude is less
    * than this are deemed to be ill-conditioned and will be removed if
    * possible. Since the operations used may move the surface by up to this
    * amount, it should be much smaller than the features of interest.
    *
    * @param minAlt minimum triangle altitude
    */
   public void setMinAltitude (double minAlt) {
      myMinAltitude = minAlt;
   }

   /**
    * Queries the minimum altitude. See {@link #setMinAltitude}.
    *
    * @return minimum triangle altitude
    */
   public double getMinAltitude() {
      return myMinAltitude;
   }

   /**
    * Sets the maximum amount by which an operation may move the surface. A
    * negative value, which is the default, causes the minimum altitude to be
    * used instead.
    *
    * @param maxDev maximum surface deviation
    */
   public void setMaxDeviation (double maxDev) {
      myMaxDeviation = maxDev;
   }

   /**
    * Queries the maximum surface deviation. See {@link #setMaxDeviation}.
    *
    * @return maximum surface deviation
    */
   public double getMaxDeviation() {
      return myMaxDeviation;
   }

   /**
    * Sets the minimum cosine of the angle between the normal of a
    * well-conditioned triangle before and after it is changed by an
    * operation. The default value is 0, which prohibits normal reversals.
    *
    * @param cos minimum normal cosine
    */
   public void setMinNormalCos (double cos) {
      myMinNormalCos = cos;
   }

   /**
    * Queries the minimum normal cosine. See {@link #setMinNormalCos}.
    *
    * @return minimum normal cosine
    */
   public double getMinNormalCos() {
      return myMinNormalCos;
   }

   /**
    * Sets whether zero-thickness sheets are removed (using {@link
    * MeshSheetCanceller}, with the maximum deviation as the tolerance)
    * before ill-conditioned triangles are removed.
    *
    * @param enable if {@code true}, enables sheet removal
    */
   public void setCancelSheets (boolean enable) {
      myCancelSheets = enable;
   }

   /**
    * Queries whether sheet removal is enabled. See {@link #setCancelSheets}.
    *
    * @return {@code true} if sheet removal is enabled
    */
   public boolean getCancelSheets() {
      return myCancelSheets;
   }

   /**
    * Marks the vertices near which sheets may occur, such as vertices on
    * the intersection contours of a CSG operation. If set, the quick check
    * for sheets considers only triangles with a marked vertex, which can
    * greatly reduce its cost. Marked vertices are also the candidates for
    * removal if {@link #setSimplifyMarkedVertices} is enabled. Marks apply
    * to the next call to {@link #recondition(PolygonalMesh)} only, and are
    * indexed by mesh vertex.
    *
    * @param marked marked vertices, or {@code null} to consider all
    * triangles
    */
   public void setMarkedVertices (boolean[] marked) {
      myMarked = marked;
   }

   /**
    * Sets whether marked vertices (see {@link #setMarkedVertices}) are
    * removed where this changes the surface by no more than the maximum
    * deviation, without creating ill-conditioned triangles. Each such vertex
    * is collapsed into the neighbor that gives the best-conditioned
    * triangles. This removes redundant vertices, such as CSG contour
    * vertices lying on a straight crease or within a planar region, while
    * leaving unmarked vertices in place.
    *
    * @param enable if {@code true}, enables removal of marked vertices
    */
   public void setSimplifyMarkedVertices (boolean enable) {
      mySimplifyMarked = enable;
   }

   /**
    * Queries whether removal of marked vertices is enabled. See {@link
    * #setSimplifyMarkedVertices}.
    *
    * @return {@code true} if removal of marked vertices is enabled
    */
   public boolean getSimplifyMarkedVertices() {
      return mySimplifyMarked;
   }

   /**
    * Returns the number of marked vertices removed by the most recent call
    * to {@link #recondition}. See {@link #setSimplifyMarkedVertices}.
    *
    * @return number of marked vertices removed
    */
   public int numSimplified() {
      return myNumSimplified;
   }

   /**
    * Returns the number of sheet clusters removed by the most recent call
    * to {@link #recondition}.
    *
    * @return number of sheet clusters removed
    */
   public int numSheetClusters() {
      return myNumSheetClusters;
   }

   /**
    * Returns the number of edge collapses performed by the most recent call
    * to {@link #recondition}.
    *
    * @return number of edge collapses
    */
   public int numCollapses() {
      return myNumCollapses;
   }

   /**
    * Returns the number of edge flips performed by the most recent call to
    * {@link #recondition}.
    *
    * @return number of edge flips
    */
   public int numFlips() {
      return myNumFlips;
   }

   /**
    * Returns the number of pinches performed by the most recent call to
    * {@link #recondition}. A pinch removes two triangles that share an edge,
    * by merging their opposite vertices.
    *
    * @return number of pinches
    */
   public int numPinches() {
      return myNumPinches;
   }

   /**
    * Returns the number of ill-conditioned triangles that remained after the
    * most recent call to {@link #recondition}.
    *
    * @return number of remaining ill-conditioned triangles
    */
   public int numRemainingBad() {
      return myNumRemainingBad;
   }

   private double maxDeviation() {
      return myMaxDeviation >= 0 ? myMaxDeviation : myMinAltitude;
   }

   /**
    * Convenience method that reconditions a mesh using a given minimum
    * altitude, with the maximum deviation set to the same value.
    *
    * @param mesh mesh to recondition
    * @param minAlt minimum triangle altitude
    * @return number of operations performed
    */
   public static int recondition (PolygonalMesh mesh, double minAlt) {
      MeshReconditioner recon = new MeshReconditioner (minAlt);
      return recon.recondition (mesh);
   }

   private boolean[] myMarked; // marked vertices, updated by merges
   private boolean myChanged; // true if the triangles were changed

   /**
    * Reconditions a mesh by removing its ill-conditioned triangles where
    * possible. The mesh must be triangular; otherwise, it is left unchanged.
    *
    * @param mesh mesh to recondition
    * @return number of operations performed
    */
   public int recondition (PolygonalMesh mesh) {
      if (!mesh.isTriangular()) {
         myMarked = null;
         return 0;
      }
      ArrayList<Point3d> pos = new ArrayList<>(mesh.numVertices());
      for (int i=0; i<mesh.numVertices(); i++) {
         pos.add (mesh.getVertex(i).getPosition());
      }
      ArrayList<int[]> tris = new ArrayList<>(mesh.numFaces());
      for (int i=0; i<mesh.numFaces(); i++) {
         tris.add (mesh.getFace(i).getVertexIndices());
      }
      int nops = recondition (pos, tris);
      if (myChanged) {
         mesh.clear();
         for (Point3d p : pos) {
            mesh.addVertex (p);
         }
         for (int[] tri : tris) {
            mesh.addFace (tri);
         }
      }
      return nops;
   }

   /**
    * Reconditions a triangle mesh given by vertex positions and triangle
    * vertex indices, as for {@link #recondition(PolygonalMesh)}. If any
    * changes are made, both lists are replaced, with unused vertices
    * removed; the position objects themselves are not modified, and may
    * be shared by the new list.
    *
    * @param pos vertex positions
    * @param tris triangle vertex indices
    * @return number of operations performed
    */
   public int recondition (ArrayList<Point3d> pos, ArrayList<int[]> tris) {
      myChanged = false;
      myNumCollapses = 0;
      myNumFlips = 0;
      myNumPinches = 0;
      myNumSimplified = 0;
      myNumRemainingBad = 0;
      myNumSheetClusters = 0;
      if (myMarked != null && myMarked.length != pos.size()) {
         myMarked = null;
      }
      if (myMinAltitude <= 0) {
         myMarked = null;
         return 0;
      }
      long tp = CsgProfiler.start();
      boolean simplify = (mySimplifyMarked && hasMarkedVertices());
      boolean hasBad = hasBadTriangles (pos, tris);
      CsgProfiler.markRecon (CsgProfiler.Phase.RC_SCAN, tp);
      if (hasBad || simplify) {
         removeBadTriangles (pos, tris, simplify);
      }
      if (myCancelSheets) {
         // Sheets are removed after the first pass, since needles and
         // zero-length edges can prevent sheet removal; the pass is then
         // repeated to remove bad triangles created by sheet removal.
         MeshSheetCanceller canceller = new MeshSheetCanceller(maxDeviation());
         canceller.setMarkedVertices (myMarked);
         tp = CsgProfiler.start();
         myNumSheetClusters = canceller.cancelSheets (pos, tris);
         if (canceller.changed()) {
            myChanged = true;
         }
         CsgProfiler.markRecon (CsgProfiler.Phase.RC_SHEETS, tp);
         myMarked = null; // mesh may have been renumbered
         if (myNumSheetClusters > 0) {
            removeBadTriangles (pos, tris, /*simplify=*/false);
         }
      }
      myMarked = null;
      return (myNumCollapses + myNumFlips + myNumPinches + myNumSimplified +
              myNumSheetClusters);
   }

   /**
    * Quick check of whether a mesh has any ill-conditioned triangles (with
    * altitude below the minimum altitude), so that the setup for removing
    * them can be skipped when it has none.
    *
    * @param mesh mesh to check
    * @return true if the mesh has ill-conditioned triangles
    */
   public boolean hasBadTriangles (PolygonalMesh mesh) {
      Vector3d u = new Vector3d();
      Vector3d v = new Vector3d();
      Vector3d n = new Vector3d();
      for (Face f : mesh.getFaces()) {
         HalfEdge he = f.firstHalfEdge();
         Point3d p0 = he.getTail().getPosition();
         Point3d p1 = he.getHead().getPosition();
         Point3d p2 = he.getNext().getHead().getPosition();
         if (isBad (p0, p1, p2, u, v, n)) {
            return true;
         }
      }
      return false;
   }

   private boolean hasBadTriangles (
      ArrayList<Point3d> pos, ArrayList<int[]> tris) {
      Vector3d u = new Vector3d();
      Vector3d v = new Vector3d();
      Vector3d n = new Vector3d();
      for (int[] tri : tris) {
         if (isBad (pos.get(tri[0]), pos.get(tri[1]), pos.get(tri[2]),
                    u, v, n)) {
            return true;
         }
      }
      return false;
   }

   private boolean isBad (
      Point3d p0, Point3d p1, Point3d p2, Vector3d u, Vector3d v, Vector3d n) {
      u.sub (p1, p0);
      v.sub (p2, p0);
      n.cross (u, v);
      double lmax = Math.max (
         p0.distance(p1), Math.max (p1.distance(p2), p2.distance(p0)));
      return lmax == 0 || n.norm()/lmax < myMinAltitude;
   }

   /**
    * Removes ill-conditioned triangles using collapses, flips and pinches,
    * rebuilding the mesh if any operations were performed. If {@code
    * simplify} is true, redundant marked vertices are removed first.
    */
   private void removeBadTriangles (
      ArrayList<Point3d> pos, ArrayList<int[]> tris, boolean simplify) {
      int numOps0 =
         myNumCollapses + myNumFlips + myNumPinches + myNumSimplified;
      myNumRemainingBad = 0;
      long tp = CsgProfiler.start();
      build (pos, tris);
      tp = CsgProfiler.markRecon (CsgProfiler.Phase.RC_BUILD, tp);
      int numTris = myTris.length;
      myInQueue = new boolean[numTris];
      myQueue = new ArrayDeque<>();
      if (simplify) {
         simplifyMarkedVertices();
      }
      tp = CsgProfiler.markRecon (CsgProfiler.Phase.RC_SIMPLIFY, tp);
      for (int ti=0; ti<numTris; ti++) {
         if (myTris[ti] != null && isBad (ti)) {
            enqueue (ti);
         }
      }
      while (!myQueue.isEmpty()) {
         int ti = myQueue.poll();
         myInQueue[ti] = false;
         if (myTris[ti] != null && isBad (ti)) {
            fixTriangle (ti);
         }
      }
      for (int ti=0; ti<numTris; ti++) {
         if (myTris[ti] != null && isBad (ti)) {
            myNumRemainingBad++;
         }
      }
      int numOps =
         myNumCollapses + myNumFlips + myNumPinches + myNumSimplified;
      tp = CsgProfiler.markRecon (CsgProfiler.Phase.RC_FIX, tp);
      if (numOps > numOps0) {
         rebuild (pos, tris);
         myChanged = true;
      }
      CsgProfiler.markRecon (CsgProfiler.Phase.RC_REBUILD, tp);
      myPos = null;
      myTris = null;
      myVtxTris = null;
      myLocked = null;
      myStamps = null;
      myInQueue = null;
      myQueue = null;
   }

   private boolean hasMarkedVertices() {
      if (myMarked != null) {
         for (boolean m : myMarked) {
            if (m) {
               return true;
            }
         }
      }
      return false;
   }

   /**
    * Removes marked vertices where possible, by collapsing each into the
    * neighbor that gives the largest minimum altitude among the resulting
    * triangles, subject to the deviation limit and to not increasing the
    * number of ill-conditioned triangles. Vertices into which marked
    * vertices are collapsed are not themselves made candidates, so that
    * unmarked vertices are kept.
    */
   private void simplifyMarkedVertices() {
      int numv = myPos.length;
      int[] cands = new int[numv];
      int ncands = 0;
      for (int vi=0; vi<numv; vi++) {
         if (myMarked[vi] && !myLocked[vi] && myVtxTris[vi].size() > 0) {
            cands[ncands++] = vi;
         }
      }
      double maxDev = maxDeviation();
      Vector3d nrm = new Vector3d();
      double[] nrms = new double[3*16];
      double[] alts = new double[16];
      // repeat, since removing one vertex can allow removal of another;
      // after the first pass, only vertices near a removal are retried
      int[] retryPass = new int[numv]; // last pass in which to retry
      boolean changed = true;
      for (int pass=0; changed && pass<4; pass++) {
         changed = false;
         for (int i=0; i<ncands; i++) {
            int u = cands[i];
            IntList utris = myVtxTris[u];
            if (utris.size() == 0 || (pass > 0 && retryPass[u] < pass)) {
               continue; // already removed, or nothing changed nearby
            }
            // unit normals of the well-conditioned triangles around u, used
            // to quickly reject neighbors that would give a large deviation
            if (nrms.length < 3*utris.size()) {
               nrms = new double[3*utris.size()];
            }
            int nn = 0;
            for (int tiIdx=0; tiIdx<utris.size(); tiIdx++) {
               int ti = utris.get(tiIdx);
               int[] tri = myTris[ti];
               if (!isBad (ti)) {
                  normal (nrm, tri[0], tri[1], tri[2]);
                  nrm.normalize();
                  nrms[nn++] = nrm.x;
                  nrms[nn++] = nrm.y;
                  nrms[nn++] = nrm.z;
               }
            }
            // neighbors within the deviation limit, with the minimum
            // altitude of the triangles that collapsing onto them would give
            Point3d pu = myPos[u];
            int[] nbrs = neighbors (u);
            if (alts.length < nbrs.length) {
               alts = new double[nbrs.length];
            }
            for (int j=0; j<nbrs.length; j++) {
               int t = nbrs[j];
               Point3d pt = myPos[t];
               double dx = pt.x-pu.x, dy = pt.y-pu.y, dz = pt.z-pu.z;
               double dev = 0;
               if (nn == 0) {
                  dev = Math.sqrt (dx*dx + dy*dy + dz*dz);
               }
               for (int k=0; k<nn && dev <= maxDev; k+=3) {
                  dev = Math.max (
                     dev, Math.abs (nrms[k]*dx + nrms[k+1]*dy + nrms[k+2]*dz));
               }
               alts[j] = (dev > maxDev ? -1 : collapseMinAltitude (u, t));
            }
            // fully check the neighbors in order of decreasing altitude,
            // taking the first valid one
            int bestT = -1;
            while (bestT == -1) {
               int jmax = -1;
               for (int j=0; j<nbrs.length; j++) {
                  if (alts[j] >= 0 && (jmax == -1 || alts[j] > alts[jmax])) {
                     jmax = j;
                  }
               }
               if (jmax == -1) {
                  break;
               }
               alts[jmax] = -1;
               if (collapseDeviation (u, nbrs[jmax], /*simplify=*/true) != INF) {
                  bestT = nbrs[jmax];
               }
            }
            if (bestT != -1) {
               doMerge (u, bestT, edgeTris (u, bestT));
               myNumSimplified++;
               changed = true;
               for (int tiIdx=0; tiIdx<myVtxTris[bestT].size(); tiIdx++) {
                  int ti = myVtxTris[bestT].get(tiIdx);
                  for (int vj : myTris[ti]) {
                     retryPass[vj] = pass+1;
                  }
               }
            }
         }
      }
   }

   /**
    * Returns the minimum altitude of the triangles that would remain around
    * t if u were collapsed onto it (without checking validity).
    */
   private double collapseMinAltitude (int u, int t) {
      double minAlt = INF;
      for (int tiIdx=0; tiIdx<myVtxTris[u].size(); tiIdx++) {
         int ti = myVtxTris[u].get(tiIdx);
         int[] tri = myTris[ti];
         if (indexOf (tri, t) == -1) {
            int k = indexOf (tri, u);
            minAlt = Math.min (
               minAlt, altitude (t, tri[(k+1)%3], tri[(k+2)%3]));
         }
      }
      return minAlt;
   }

   /* ---- setup and output ---- */

   private int nextStamp() {
      if (++myStampVal == Integer.MAX_VALUE) {
         java.util.Arrays.fill (myStamps, 0);
         myStampVal = 1;
      }
      return myStampVal;
   }

   private void build (ArrayList<Point3d> pos, ArrayList<int[]> tris) {
      int numv = pos.size();
      myPos = new Point3d[numv];
      myVtxTris = new IntList[numv];
      for (int i=0; i<numv; i++) {
         // positions are referenced rather than copied, since they are not
         // modified
         myPos[i] = pos.get(i);
         myVtxTris[i] = new IntList(6);
      }
      myTris = new int[tris.size()][];
      for (int ti=0; ti<myTris.length; ti++) {
         int[] idxs = tris.get(ti);
         myTris[ti] = new int[] { idxs[0], idxs[1], idxs[2] };
         for (int k=0; k<3; k++) {
            myVtxTris[idxs[k]].add (ti);
         }
      }
      myLocked = new boolean[numv];
      myStamps = new int[numv];
      myStampVal = 0;
      // lock vertices of degenerate triangles; vertices of non-manifold
      // edges are locked by the fan test below
      for (int[] tri : myTris) {
         if (tri[0] == tri[1] || tri[1] == tri[2] || tri[2] == tri[0]) {
            for (int k=0; k<3; k++) {
               myLocked[tri[k]] = true;
            }
         }
      }
      // lock vertices whose neighborhoods are not a single fan (which
      // includes vertices of edges with more than two triangles)
      for (int vi=0; vi<numv; vi++) {
         if (!myLocked[vi] && !isManifoldVertex (vi)) {
            myLocked[vi] = true;
         }
      }
   }

   private void rebuild (ArrayList<Point3d> pos, ArrayList<int[]> tris) {
      int numv = myPos.length;
      int[] newIdx = new int[numv];
      for (int i=0; i<numv; i++) {
         newIdx[i] = -1;
      }
      ArrayList<Point3d> pnts = new ArrayList<>();
      ArrayList<int[]> faces = new ArrayList<>();
      for (int[] tri : myTris) {
         if (tri != null) {
            int[] face = new int[3];
            for (int k=0; k<3; k++) {
               int vi = tri[k];
               if (newIdx[vi] == -1) {
                  newIdx[vi] = pnts.size();
                  pnts.add (myPos[vi]);
               }
               face[k] = newIdx[vi];
            }
            faces.add (face);
         }
      }
      if (myMarked != null) {
         boolean[] marked = new boolean[pnts.size()];
         for (int i=0; i<numv; i++) {
            if (newIdx[i] != -1 && myMarked[i]) {
               marked[newIdx[i]] = true;
            }
         }
         myMarked = marked;
      }
      pos.clear();
      pos.addAll (pnts);
      tris.clear();
      tris.addAll (faces);
   }

   /**
    * Returns true if the triangles around a vertex form a single fan, closed
    * or open, with each edge used at most once in each direction.
    */
   private boolean isManifoldVertex (int vi) {
      IntList tris = myVtxTris[vi];
      int n = tris.size();
      if (n == 0) {
         return true;
      }
      // for each triangle (vi, x, y), record x -> y
      int[] xs = new int[n];
      int[] ys = new int[n];
      for (int i=0; i<n; i++) {
         int[] tri = myTris[tris.get(i)];
         int k = indexOf (tri, vi);
         xs[i] = tri[(k+1)%3];
         ys[i] = tri[(k+2)%3];
         for (int j=0; j<i; j++) {
            if (xs[j] == xs[i] || ys[j] == ys[i]) {
               return false;
            }
         }
      }
      // find start: an x which is not a y (boundary), or any x if closed
      int start = -1;
      for (int i=0; i<n; i++) {
         if (indexOfList (ys, xs[i]) == -1) {
            if (start != -1) {
               return false; // more than one boundary fan
            }
            start = i;
         }
      }
      if (start == -1) {
         start = 0;
      }
      int cnt = 0;
      int i = start;
      while (i != -1 && cnt <= n) {
         cnt++;
         i = indexOfList (xs, ys[i]);
         if (i == start) {
            break;
         }
      }
      return cnt == n;
   }

   private static int indexOf (int[] tri, int vi) {
      return tri[0] == vi ? 0 : (tri[1] == vi ? 1 : (tri[2] == vi ? 2 : -1));
   }

   private static int indexOfList (int[] list, int v) {
      for (int i=0; i<list.length; i++) {
         if (list[i] == v) {
            return i;
         }
      }
      return -1;
   }

   private void enqueue (int ti) {
      if (!myInQueue[ti]) {
         myInQueue[ti] = true;
         myQueue.add (ti);
      }
   }

   /* ---- geometry ---- */

   /**
    * Computes the (unnormalized) normal of a triangle, whose magnitude is
    * twice its area.
    */
   private void normal (Vector3d nrm, int a, int b, int c) {
      Point3d p0 = myPos[a];
      Point3d p1 = myPos[b];
      Point3d p2 = myPos[c];
      double ux = p1.x-p0.x, uy = p1.y-p0.y, uz = p1.z-p0.z;
      double vx = p2.x-p0.x, vy = p2.y-p0.y, vz = p2.z-p0.z;
      nrm.set (uy*vz-uz*vy, uz*vx-ux*vz, ux*vy-uy*vx);
   }

   private double altitude (int a, int b, int c) {
      Point3d p0 = myPos[a];
      Point3d p1 = myPos[b];
      Point3d p2 = myPos[c];
      double ux = p1.x-p0.x, uy = p1.y-p0.y, uz = p1.z-p0.z;
      double vx = p2.x-p0.x, vy = p2.y-p0.y, vz = p2.z-p0.z;
      double wx = p2.x-p1.x, wy = p2.y-p1.y, wz = p2.z-p1.z;
      double nx = uy*vz-uz*vy, ny = uz*vx-ux*vz, nz = ux*vy-uy*vx;
      double lsqr = Math.max (
         ux*ux+uy*uy+uz*uz, Math.max (vx*vx+vy*vy+vz*vz, wx*wx+wy*wy+wz*wz));
      if (lsqr == 0) {
         return 0;
      }
      return Math.sqrt (nx*nx+ny*ny+nz*nz)/Math.sqrt (lsqr);
   }

   private boolean isBad (int a, int b, int c) {
      return altitude (a, b, c) < myMinAltitude;
   }

   private boolean isBad (int ti) {
      int[] tri = myTris[ti];
      return isBad (tri[0], tri[1], tri[2]);
   }

   /**
    * Distance from point p to the line through a and b.
    */
   private double distanceToLine (int p, int a, int b) {
      Vector3d u = new Vector3d();
      Vector3d d = new Vector3d();
      u.sub (myPos[b], myPos[a]);
      d.sub (myPos[p], myPos[a]);
      double len = u.norm();
      if (len == 0) {
         return d.norm();
      }
      Vector3d x = new Vector3d();
      x.cross (u, d);
      return x.norm()/len;
   }

   /**
    * Distance from point p to the plane of triangle (a,b,c), which is assumed
    * to be well-conditioned.
    */
   private double distanceToPlane (int p, int a, int b, int c) {
      Vector3d nrm = new Vector3d();
      normal (nrm, a, b, c);
      nrm.normalize();
      Vector3d d = new Vector3d();
      d.sub (myPos[p], myPos[a]);
      return Math.abs (nrm.dot (d));
   }

   /* ---- topology helpers ---- */

   /**
    * Returns the triangles containing both a and b.
    */
   private IntList edgeTris (int a, int b) {
      IntList tris = new IntList(2);
      for (int tiIdx=0; tiIdx<myVtxTris[a].size(); tiIdx++) {
         int ti = myVtxTris[a].get(tiIdx);
         if (indexOf (myTris[ti], b) != -1) {
            tris.add (ti);
         }
      }
      return tris;
   }

   /**
    * Returns, in sorted order with repeats, the vertices other than vi of
    * the triangles containing vi. Each triangle contributes each of its
    * other vertices at most once, so the number of times a vertex vj appears
    * equals the number of triangles containing edge (vi,vj).
    */
   private int[] sortedNeighborList (int vi) {
      IntList tris = myVtxTris[vi];
      int[] list = new int[2*tris.size()];
      int n = 0;
      for (int tiIdx=0; tiIdx<tris.size(); tiIdx++) {
         int ti = tris.get(tiIdx);
         int[] tri = myTris[ti];
         for (int k=0; k<3; k++) {
            int vj = tri[k];
            if (vj != vi && (k == 0 || tri[k-1] != vj) &&
                (k < 2 || tri[0] != vj)) {
               list[n++] = vj;
            }
         }
      }
      if (n < list.length) {
         list = java.util.Arrays.copyOf (list, n);
      }
      java.util.Arrays.sort (list);
      return list;
   }

   /**
    * Returns the neighbors of vi as a sorted array without repeats.
    */
   private int[] neighbors (int vi) {
      int[] list = sortedNeighborList (vi);
      int n = 0;
      for (int i=0; i<list.length; i++) {
         if (n == 0 || list[n-1] != list[i]) {
            list[n++] = list[i];
         }
      }
      return n < list.length ? java.util.Arrays.copyOf (list, n) : list;
   }

   private boolean isNeighbor (int vi, int vj) {
      for (int tiIdx=0; tiIdx<myVtxTris[vi].size(); tiIdx++) {
         int ti = myVtxTris[vi].get(tiIdx);
         int[] tri = myTris[ti];
         if (indexOf (tri, vj) != -1 && vj != vi) {
            return true;
         }
      }
      return false;
   }

   /**
    * Returns true if boundary vertex u has exactly two boundary neighbors,
    * t and w, and u lies within the deviation limit of the line through t
    * and w.
    */
   private boolean boundaryIsStraight (int u, int t) {
      IntList tris = myVtxTris[u];
      int w = -1;
      int nbnd = 0;
      for (int tiIdx=0; tiIdx<tris.size(); tiIdx++) {
         int[] tri = myTris[tris.get(tiIdx)];
         int k = indexOf (tri, u);
         int x = tri[(k+1)%3]; // edge (u,x) is open if no (x,u) exists
         int y = tri[(k+2)%3]; // edge (y,u) is open if no (u,y) exists
         boolean xOpen = true, yOpen = true;
         for (int tjIdx=0; tjIdx<tris.size(); tjIdx++) {
            int[] trj = myTris[tris.get(tjIdx)];
            int kj = indexOf (trj, u);
            if (trj[(kj+2)%3] == x) {
               xOpen = false;
            }
            if (trj[(kj+1)%3] == y) {
               yOpen = false;
            }
         }
         if (xOpen) {
            nbnd++;
            if (x != t) w = x;
         }
         if (yOpen) {
            nbnd++;
            if (y != t) w = y;
         }
      }
      if (nbnd != 2 || w == -1) {
         return false;
      }
      Vector3d d = new Vector3d();
      Vector3d r = new Vector3d();
      d.sub (myPos[w], myPos[t]);
      r.sub (myPos[u], myPos[t]);
      double len = d.norm();
      if (len == 0) {
         return r.norm() <= maxDeviation();
      }
      Vector3d x = new Vector3d();
      x.cross (d, r);
      return x.norm()/len <= maxDeviation();
   }

   private boolean isBoundaryVertex (int vi) {
      // vi is on the boundary if some edge (vi,vj) has only one triangle;
      // assumes vi is not locked, so that each such edge occurs at most
      // once in each direction among the triangles (vi,x,y)
      IntList tris = myVtxTris[vi];
      for (int tiIdx=0; tiIdx<tris.size(); tiIdx++) {
         int ti = tris.get(tiIdx);
         int[] tri = myTris[ti];
         int x = tri[(indexOf (tri, vi)+1)%3];
         boolean found = false;
         for (int tjIdx=0; tjIdx<tris.size(); tjIdx++) {
            int tj = tris.get(tjIdx);
            int[] trj = myTris[tj];
            if (trj[(indexOf (trj, vi)+2)%3] == x) {
               found = true;
               break;
            }
         }
         if (!found) {
            return true;
         }
      }
      return false;
   }

   /**
    * Returns the triangle, other than ti, that contains a and b, or -1 if
    * there is none.
    */
   private int otherEdgeTri (int ti, int a, int b) {
      for (int tjIdx=0; tjIdx<myVtxTris[a].size(); tjIdx++) {
         int tj = myVtxTris[a].get(tjIdx);
         if (tj != ti && indexOf (myTris[tj], b) != -1) {
            return tj;
         }
      }
      return -1;
   }

   private static int thirdVertex (int[] tri, int a, int b) {
      for (int v : tri) {
         if (v != a && v != b) {
            return v;
         }
      }
      return -1;
   }

   /**
    * Returns true if some existing triangle other than skipTi uses the same
    * three vertices.
    */
   private boolean triangleExists (int a, int b, int c, int skipTi) {
      for (int tiIdx=0; tiIdx<myVtxTris[a].size(); tiIdx++) {
         int ti = myVtxTris[a].get(tiIdx);
         if (ti != skipTi) {
            int[] tri = myTris[ti];
            if (indexOf (tri, b) != -1 && indexOf (tri, c) != -1) {
               return true;
            }
         }
      }
      return false;
   }

   /* ---- operations ---- */

   private static final double INF = Double.POSITIVE_INFINITY;

   // best operation found by fixTriangle()
   private double myBestDev;
   private double myBestDisp;

   /**
    * Returns true if an operation with deviation dev and vertex
    * displacement disp is valid and better than the best found so far.
    * Operations are compared by deviation, and then by displacement.
    */
   private boolean isBetter (double dev, double disp) {
      if (dev > maxDeviation() || dev == INF) {
         return false;
      }
      if (dev < myBestDev || (dev == myBestDev && disp < myBestDisp)) {
         myBestDev = dev;
         myBestDisp = disp;
         return true;
      }
      return false;
   }

   /**
    * Attempts to remove an ill-conditioned triangle, by choosing the valid
    * operation with the smallest deviation. If several operations have the
    * same deviation, the one that displaces vertices the least is chosen.
    */
   private boolean fixTriangle (int ti) {
      int[] tri = myTris[ti];
      myBestDev = INF;
      myBestDisp = INF;
      int bestU = -1, bestT = -1;   // collapse u onto t
      int bestFlipK = -1;           // flip edge (tri[k], tri[k+1])
      int bestPinchK = -1;          // pinch edge (tri[k], tri[k+1])
      boolean bestPinchRev = false;

      // longest edge, which is the only one considered for flipping and
      // pinching
      int kmax = 0;
      double lmax = -1;
      for (int k=0; k<3; k++) {
         double len = myPos[tri[k]].distance (myPos[tri[(k+1)%3]]);
         if (len > lmax) {
            lmax = len;
            kmax = k;
         }
      }
      for (int k=0; k<3; k++) {
         int a = tri[k];
         int b = tri[(k+1)%3];
         double len = myPos[a].distance (myPos[b]);
         if (isBetter (collapseDeviation (a, b), len)) {
            bestU = a; bestT = b; bestFlipK = -1; bestPinchK = -1;
         }
         if (isBetter (collapseDeviation (b, a), len)) {
            bestU = b; bestT = a; bestFlipK = -1; bestPinchK = -1;
         }
         if (k == kmax) {
            if (isBetter (flipDeviation (ti, k), 0)) {
               bestFlipK = k; bestPinchK = -1;
            }
            for (int rev=0; rev<2; rev++) {
               double dev = pinchDeviation (ti, k, rev==1);
               if (dev != INF) {
                  // pinchDeviation() succeeded, so the opposite triangle
                  // exists
                  int v = tri[(k+2)%3];
                  int si = otherEdgeTri (ti, a, b);
                  int w = thirdVertex (myTris[si], a, b);
                  if (isBetter (dev, myPos[v].distance (myPos[w]))) {
                     bestFlipK = -1; bestPinchK = k;
                     bestPinchRev = (rev==1);
                  }
               }
            }
         }
      }
      if (myBestDev == INF) {
         return false;
      }
      if (bestFlipK != -1) {
         doFlip (ti, bestFlipK);
         myNumFlips++;
      }
      else if (bestPinchK != -1) {
         doPinch (ti, bestPinchK, bestPinchRev);
         myNumPinches++;
      }
      else {
         doMerge (bestU, bestT, edgeTris (bestU, bestT));
         myNumCollapses++;
      }
      return true;
   }

   /**
    * Checks whether vertex u can be collapsed onto vertex t, and if so,
    * returns the resulting surface deviation. Otherwise, returns infinity.
    */
   private double collapseDeviation (int u, int t) {
      return collapseDeviation (u, t, /*simplify=*/false);
   }

   /**
    * Checks whether vertex u can be collapsed onto vertex t, and if so,
    * returns the resulting surface deviation. Otherwise, returns infinity.
    * If {@code simplify} is true, the collapse need not reduce the number of
    * ill-conditioned triangles, but must not increase it.
    */
   private double collapseDeviation (int u, int t, boolean simplify) {
      if (myLocked[u] || myLocked[t]) {
         return INF;
      }
      IntList etris = edgeTris (u, t);
      if (etris.size() == 0 || etris.size() > 2) {
         return INF;
      }
      if (etris.size() == 2 && isBoundaryVertex (u)) {
         return INF;
      }
      if (etris.size() == 1 && !boundaryIsStraight (u, t)) {
         // (u,t) is an open edge: moving u to t must not change the
         // boundary curve by more than the deviation limit
         return INF;
      }
      HashSet<Integer> opposite = new HashSet<>();
      for (int tiIdx=0; tiIdx<etris.size(); tiIdx++) {
         int ti = etris.get(tiIdx);
         opposite.add (thirdVertex (myTris[ti], u, t));
      }
      return mergeDeviation (u, t, etris, opposite, simplify);
   }

   // minimum altitude of the new triangles, computed by mergeDeviation()
   private double myMergeMinAlt;

   /**
    * Checks whether vertex u can be merged into vertex t, with the triangles
    * in {@code removed} being deleted, and if so, returns the resulting
    * surface deviation. Otherwise, returns infinity. {@code opposite}
    * contains the vertices, other than u and t, of the removed triangles.
    * If {@code simplify} is true, the merge need not reduce the number of
    * ill-conditioned triangles, but must not increase it.
    */
   private double mergeDeviation (
      int u, int t, IntList removed, HashSet<Integer> opposite,
      boolean simplify) {
      // link condition: common neighbors of u and t must be contained in
      // the opposite vertices
      int stamp = nextStamp();
      for (int tiIdx=0; tiIdx<myVtxTris[u].size(); tiIdx++) {
         int ti = myVtxTris[u].get(tiIdx);
         for (int vj : myTris[ti]) {
            myStamps[vj] = stamp;
         }
      }
      for (int tiIdx=0; tiIdx<myVtxTris[t].size(); tiIdx++) {
         int ti = myVtxTris[t].get(tiIdx);
         for (int vj : myTris[ti]) {
            if (myStamps[vj] == stamp && vj != u && vj != t &&
                !opposite.contains (vj)) {
               return INF;
            }
         }
      }
      // area weighted normal of the well-conditioned triangles around u
      Vector3d vnrm = new Vector3d();
      Vector3d nrm0 = new Vector3d();
      Vector3d nrm1 = new Vector3d();
      Vector3d disp = new Vector3d();
      disp.sub (myPos[t], myPos[u]);
      double dev = 0;
      int oldBad = 0;
      int newBad = 0;
      double minAlt = INF;
      boolean haveGood = false;
      for (int tiIdx=0; tiIdx<removed.size(); tiIdx++) {
         int ti = removed.get(tiIdx);
         if (indexOf (myTris[ti], u) == -1 && isBad (ti)) {
            oldBad++;
         }
      }
      for (int tiIdx=0; tiIdx<myVtxTris[u].size(); tiIdx++) {
         int ti = myVtxTris[u].get(tiIdx);
         int[] tri = myTris[ti];
         boolean bad = isBad (ti);
         if (bad) {
            oldBad++;
         }
         else {
            normal (nrm0, tri[0], tri[1], tri[2]);
            vnrm.add (nrm0);
            dev = Math.max (dev, Math.abs (nrm0.dot (disp))/nrm0.norm());
            haveGood = true;
         }
      }
      if (!haveGood) {
         dev = disp.norm();
      }
      if (dev > maxDeviation()) {
         return INF;
      }
      for (int tiIdx=0; tiIdx<myVtxTris[u].size(); tiIdx++) {
         int ti = myVtxTris[u].get(tiIdx);
         if (removed.contains (ti)) {
            continue;
         }
         int[] tri = myTris[ti];
         int k = indexOf (tri, u);
         int b = tri[(k+1)%3];
         int c = tri[(k+2)%3];
         if (triangleExists (t, b, c, ti)) {
            return INF;
         }
         boolean oldIsBad = isBad (u, b, c);
         double alt = altitude (t, b, c);
         boolean newIsBad = (alt < myMinAltitude);
         minAlt = Math.min (minAlt, alt);
         normal (nrm1, t, b, c);
         if (!oldIsBad) {
            normal (nrm0, u, b, c);
            if (nrm1.dot (nrm0) <= myMinNormalCos*nrm1.norm()*nrm0.norm()) {
               return INF;
            }
         }
         else if (!newIsBad) {
            if (nrm1.dot (vnrm) <= 0) {
               return INF;
            }
         }
         if (newIsBad) {
            newBad++;
         }
      }
      if (simplify ? newBad > oldBad : newBad >= oldBad) {
         return INF;
      }
      myMergeMinAlt = minAlt;
      return dev;
   }

   /**
    * Checks whether the edge (a,b) = (tri[k], tri[k+1]) of triangle ti can be
    * "pinched", and if so, returns the resulting surface deviation; otherwise,
    * returns infinity. Pinching removes ti = (a,b,v) and the triangle
    * (b,a,w) on the other side of (a,b) by merging w into v (or v into w if
    * {@code reverse} is true). It is equivalent to flipping (a,b) and then
    * collapsing the edge (v,w), and handles cases where both triangles are
    * caps with v and w (nearly) coincident, as arises from T-junctions
    * along a sharp edge.
    */
   private double pinchDeviation (int ti, int k, boolean reverse) {
      int[] tri = myTris[ti];
      int a = tri[k];
      int b = tri[(k+1)%3];
      int v = tri[(k+2)%3];
      if (myLocked[a] || myLocked[b]) {
         return INF;
      }
      IntList etris = edgeTris (a, b);
      if (etris.size() != 2) {
         return INF;
      }
      int si = (etris.get(0) == ti ? etris.get(1) : etris.get(0));
      int[] stri = myTris[si];
      int ks = indexOf (stri, b);
      if (stri[(ks+1)%3] != a) {
         return INF;
      }
      int w = stri[(ks+2)%3];
      if (v == w || isNeighbor (v, w)) {
         return INF;
      }
      int u = reverse ? v : w;
      int t = reverse ? w : v;
      if (myLocked[u] || myLocked[t] || isBoundaryVertex (u)) {
         return INF;
      }
      HashSet<Integer> opposite = new HashSet<>();
      opposite.add (a);
      opposite.add (b);
      return mergeDeviation (u, t, etris, opposite, /*simplify=*/false);
   }

   /**
    * Checks whether the edge (tri[k], tri[k+1]) of triangle ti can be
    * flipped, and if so, returns the resulting surface deviation. Otherwise,
    * returns infinity.
    */
   private double flipDeviation (int ti, int k) {
      int[] tri = myTris[ti];
      int a = tri[k];
      int b = tri[(k+1)%3];
      int v = tri[(k+2)%3];
      if (myLocked[a] || myLocked[b]) {
         return INF;
      }
      IntList etris = edgeTris (a, b);
      if (etris.size() != 2) {
         return INF;
      }
      int si = (etris.get(0) == ti ? etris.get(1) : etris.get(0));
      int[] stri = myTris[si];
      int ks = indexOf (stri, b);
      if (stri[(ks+1)%3] != a) {
         return INF; // inconsistent orientation
      }
      int w = stri[(ks+2)%3];
      if (v == w || isNeighbor (v, w)) {
         return INF;
      }
      boolean tBad = isBad (ti);
      boolean sBad = isBad (si);
      // reference normal from the well-conditioned original triangle(s)
      Vector3d ref = new Vector3d();
      Vector3d nrm = new Vector3d();
      if (!tBad) {
         normal (nrm, a, b, v);
         ref.add (nrm);
      }
      if (!sBad) {
         normal (nrm, b, a, w);
         ref.add (nrm);
      }
      if (tBad && sBad) {
         return INF;
      }
      // new triangles are (v,a,w) and (w,b,v)
      int newBad = 0;
      normal (nrm, v, a, w);
      if (nrm.dot (ref) <= myMinNormalCos*nrm.norm()*ref.norm()) {
         return INF;
      }
      if (isBad (v, a, w)) {
         newBad++;
      }
      normal (nrm, w, b, v);
      if (nrm.dot (ref) <= myMinNormalCos*nrm.norm()*ref.norm()) {
         return INF;
      }
      if (isBad (w, b, v)) {
         newBad++;
      }
      int oldBad = (tBad ? 1 : 0) + (sBad ? 1 : 0);
      if (newBad >= oldBad) {
         return INF;
      }
      double dev = Math.min (distanceToLine (v, a, b), distanceToLine (w, a, b));
      if (!sBad) {
         dev = Math.max (dev, distanceToPlane (v, b, a, w));
      }
      if (!tBad) {
         dev = Math.max (dev, distanceToPlane (w, a, b, v));
      }
      return dev;
   }

   private void doPinch (int ti, int k, boolean reverse) {
      int[] tri = myTris[ti];
      int a = tri[k];
      int b = tri[(k+1)%3];
      int v = tri[(k+2)%3];
      IntList etris = edgeTris (a, b);
      int si = (etris.get(0) == ti ? etris.get(1) : etris.get(0));
      int[] stri = myTris[si];
      int w = stri[(indexOf (stri, b)+2)%3];
      if (reverse) {
         doMerge (v, w, etris);
      }
      else {
         doMerge (w, v, etris);
      }
      for (int vj : new int[] { a, b }) {
         for (int tjIdx=0; tjIdx<myVtxTris[vj].size(); tjIdx++) {
            int tj = myVtxTris[vj].get(tjIdx);
            if (isBad (tj)) {
               enqueue (tj);
            }
         }
      }
   }

   /**
    * Merges vertex u into vertex t, after deleting the triangles in
    * {@code removed}.
    */
   private void doMerge (int u, int t, IntList removed) {
      for (int tiIdx=0; tiIdx<removed.size(); tiIdx++) {
         int ti = removed.get(tiIdx);
         for (int vj : myTris[ti]) {
            myVtxTris[vj].remove (ti);
         }
         myTris[ti] = null;
      }
      // move remaining triangles of u to t
      IntList utris = myVtxTris[u];
      for (int tiIdx=0; tiIdx<utris.size(); tiIdx++) {
         int ti = utris.get(tiIdx);
         int[] tri = myTris[ti];
         tri[indexOf (tri, u)] = t;
         myVtxTris[t].add (ti);
      }
      utris.clear();
      if (myMarked != null && myMarked[u]) {
         myMarked[t] = true;
      }
      // re-examine all triangles around t, since their neighbors changed
      for (int tiIdx=0; tiIdx<myVtxTris[t].size(); tiIdx++) {
         int ti = myVtxTris[t].get(tiIdx);
         if (isBad (ti)) {
            enqueue (ti);
         }
      }
   }

   private void doFlip (int ti, int k) {
      int[] tri = myTris[ti];
      int a = tri[k];
      int b = tri[(k+1)%3];
      int v = tri[(k+2)%3];
      IntList etris = edgeTris (a, b);
      int si = (etris.get(0) == ti ? etris.get(1) : etris.get(0));
      int[] stri = myTris[si];
      int w = stri[(indexOf (stri, b)+2)%3];
      // ti becomes (v,a,w), si becomes (w,b,v)
      myTris[ti] = new int[] { v, a, w };
      myTris[si] = new int[] { w, b, v };
      myVtxTris[b].remove (ti);
      myVtxTris[a].remove (si);
      myVtxTris[w].add (ti);
      myVtxTris[v].add (si);
      for (int vj : new int[] { a, b, v, w }) {
         for (int tjIdx=0; tjIdx<myVtxTris[vj].size(); tjIdx++) {
            int tj = myVtxTris[vj].get(tjIdx);
            if (isBad (tj)) {
               enqueue (tj);
            }
         }
      }
   }

   /**
    * Growable list of ints, used for vertex and edge triangle lists.
    */
   private static class IntList {
      int[] myVals;
      int mySize;

      IntList (int cap) {
         myVals = new int[cap];
      }

      int size() {
         return mySize;
      }

      int get (int i) {
         return myVals[i];
      }

      void add (int val) {
         if (mySize == myVals.length) {
            myVals = java.util.Arrays.copyOf (myVals, 2*mySize+2);
         }
         myVals[mySize++] = val;
      }

      boolean contains (int val) {
         for (int i=0; i<mySize; i++) {
            if (myVals[i] == val) {
               return true;
            }
         }
         return false;
      }

      /**
       * Removes the first occurrence of val, preserving the order of the
       * remaining elements.
       */
      void remove (int val) {
         for (int i=0; i<mySize; i++) {
            if (myVals[i] == val) {
               System.arraycopy (myVals, i+1, myVals, i, mySize-i-1);
               mySize--;
               return;
            }
         }
      }

      void clear() {
         mySize = 0;
      }
   }
}
