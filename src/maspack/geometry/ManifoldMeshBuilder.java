/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.*;

import maspack.collision.CsgProfiler;
import maspack.matrix.*;
import maspack.util.*;

/**
 * Builds a {@link PolygonalMesh} from a raw triangle list (such as the
 * output of a CSG operation), cleaning it up so that the result is
 * manifold where possible. The steps are:
 *
 * <ul>
 * <li>if a recondition tolerance is set, the endpoints of short edges are
 * welded, and the triangles are reconditioned using a {@link
 * MeshReconditioner};
 * <li>if topology repair is enabled (the default), exactly opposed
 * triangle pairs and zero-volume components are removed, and vertices
 * whose incident triangles form more than one fan are split, so that each
 * fan gets its own vertex.
 * </ul>
 *
 * <p>Counts describing what was done, and the topology of the result, are
 * available after each call to {@link #build}.
 */
public class ManifoldMeshBuilder {

   // odd constant used to scramble long dart keys. Long.hashCode() is
   // the xor of the two halves, which collides badly for (tail,head) pairs
   private static final long KEY_SCRAMBLE = 0x9E3779B97F4A7C15L;

   /**
    * Returns a hash key for the directed edge from {@code tail} to {@code
    * head}.
    */
   private static long dartKey (int tail, int head) {
      // scrambled (bijectively) so that Long hash codes spread well
      return ((((long)tail) << 32) | (head & 0xffffffffL))*KEY_SCRAMBLE;
   }

   public static final double DEFAULT_WELD_FACTOR = 1e4;

   // settings
   private double myPositionTol = -1;
   private double myReconTol = 0;
   private double myEpsilonFactor = 0;
   private double myWeldFactor = DEFAULT_WELD_FACTOR;
   private boolean mySimplify = true;
   private boolean myWeldCancel = true;
   private boolean myCancelSheets = true;
   private boolean myRepairTopology = true;

   // results
   private int numWeldFallbacks;   // short-edge welds rejected
   private int numRemainingBad;    // bad triangles left after recondition
   private int numSheetClusters;   // sheet clusters removed
   private int numSplitVertices;   // vertices added by topology repair
   // output topology, known when topology repair is enabled: directed
   // edges occurring more than once, directed edges with no opposite, and
   // vertices used by no triangle
   private boolean myTopologyKnown;
   private int numDuplicateDarts;  // repeat occurrences
   private int numUnpairedDarts;
   private int numUnusedVertices;
   private PolygonalMesh myMesh;

   /**
    * Creates a builder with default settings.
    */
   public ManifoldMeshBuilder() {
   }

   /**
    * Sets the absolute position tolerance, which scales the weld and
    * round-off tolerances and is used to detect zero-volume components. A
    * negative value (the default) selects an automatic tolerance of {@code
    * 2e-13} times the largest absolute vertex coordinate.
    *
    * @param tol position tolerance
    */
   public void setPositionTol (double tol) {
      myPositionTol = tol;
   }

   /**
    * Returns the position tolerance. See {@link #setPositionTol}.
    *
    * @return position tolerance
    */
   public double getPositionTol() {
      return myPositionTol;
   }

   /**
    * Sets the absolute tolerance used to recondition the triangles (see
    * {@link MeshReconditioner}). A value {@code <= 0} (the default)
    * disables reconditioning and short-edge welding.
    *
    * @param tol recondition tolerance
    */
   public void setReconditionTol (double tol) {
      myReconTol = tol;
   }

   /**
    * Returns the recondition tolerance. See {@link #setReconditionTol}.
    *
    * @return recondition tolerance
    */
   public double getReconditionTol() {
      return myReconTol;
   }

   /**
    * Sets the factor, times the position tolerance, of the welding
    * tolerance for short edges, used when reconditioning is enabled. 0
    * disables welding. The default is {@link #DEFAULT_WELD_FACTOR}.
    *
    * @param factor weld factor
    */
   public void setWeldFactor (double factor) {
      myWeldFactor = factor;
   }

   /**
    * Returns the weld factor. See {@link #setWeldFactor}.
    *
    * @return weld factor
    */
   public double getWeldFactor() {
      return myWeldFactor;
   }

   /**
    * Sets the factor, times the position tolerance, of the tolerance of a
    * round-off cleanup (a light reconditioning) applied when
    * reconditioning is disabled. 0 (the default) disables it.
    *
    * @param factor epsilon factor
    */
   public void setEpsilonFactor (double factor) {
      myEpsilonFactor = factor;
   }

   /**
    * Returns the epsilon factor. See {@link #setEpsilonFactor}.
    *
    * @return epsilon factor
    */
   public double getEpsilonFactor() {
      return myEpsilonFactor;
   }

   /**
    * Enables removal of redundant marked vertices during reconditioning
    * (see {@link MeshReconditioner#setSimplifyMarkedVertices}). The
    * default is {@code true}.
    *
    * @param enable if {@code true}, enables simplification
    */
   public void setSimplifyMarkedVertices (boolean enable) {
      mySimplify = enable;
   }

   /**
    * Queries whether marked vertices are simplified. See {@link
    * #setSimplifyMarkedVertices}.
    *
    * @return {@code true} if simplification is enabled
    */
   public boolean getSimplifyMarkedVertices() {
      return mySimplify;
   }

   /**
    * Enables removal of oppositely oriented triangle pairs created by
    * short-edge welding (collapsed zero-thickness sheets). The default is
    * {@code true}.
    *
    * @param enable if {@code true}, enables removal
    */
   public void setWeldCancel (boolean enable) {
      myWeldCancel = enable;
   }

   /**
    * Queries whether welded sheets are removed. See {@link #setWeldCancel}.
    *
    * @return {@code true} if removal is enabled
    */
   public boolean getWeldCancel() {
      return myWeldCancel;
   }

   /**
    * Enables sheet cancelling during reconditioning (see {@link
    * MeshReconditioner#setCancelSheets}). The default is {@code true}.
    *
    * @param enable if {@code true}, enables sheet cancelling
    */
   public void setCancelSheets (boolean enable) {
      myCancelSheets = enable;
   }

   /**
    * Queries whether sheets are cancelled during reconditioning. See
    * {@link #setCancelSheets}.
    *
    * @return {@code true} if sheet cancelling is enabled
    */
   public boolean getCancelSheets() {
      return myCancelSheets;
   }

   /**
    * Enables topology repair: removal of exactly opposed triangle pairs
    * and zero-volume components, and splitting of non-manifold vertices.
    * It also determines the topology of the result cheaply (see {@link
    * #isManifold} and {@link #isClosed}). The default is {@code true}.
    *
    * @param enable if {@code true}, enables topology repair
    */
   public void setRepairTopology (boolean enable) {
      myRepairTopology = enable;
   }

   /**
    * Queries whether topology repair is enabled. See {@link
    * #setRepairTopology}.
    *
    * @return {@code true} if topology repair is enabled
    */
   public boolean getRepairTopology() {
      return myRepairTopology;
   }

   /**
    * Returns the number of short-edge weld attempts rejected (because
    * they would have added edge defects) in the last build.
    *
    * @return number of weld fallbacks
    */
   public int numWeldFallbacks() {
      return numWeldFallbacks;
   }

   /**
    * Returns the number of bad triangles left after reconditioning in the
    * last build.
    *
    * @return number of remaining bad triangles
    */
   public int numRemainingBad() {
      return numRemainingBad;
   }

   /**
    * Returns the number of sheet clusters removed by reconditioning in the
    * last build.
    *
    * @return number of sheet clusters
    */
   public int numSheetClusters() {
      return numSheetClusters;
   }

   /**
    * Returns the number of vertices added by splitting non-manifold
    * vertices in the last build.
    *
    * @return number of split vertices
    */
   public int numSplitVertices() {
      return numSplitVertices;
   }

   /**
    * Queries whether the topology of the last result was determined
    * during the build, which is the case when topology repair is enabled.
    * Otherwise, {@link #isManifold} and {@link #isClosed} query the mesh,
    * and the edge and vertex counts are -1.
    *
    * @return {@code true} if the topology is known
    */
   public boolean isTopologyKnown() {
      return myTopologyKnown;
   }

   /**
    * Returns the number of repeat occurrences of directed edges in the
    * last result (before splitting), or -1 if the topology is not known.
    *
    * @return number of duplicate directed edges
    */
   public int numDuplicateEdges() {
      return myTopologyKnown ? numDuplicateDarts : -1;
   }

   /**
    * Returns the number of directed edges with no opposite in the last
    * result, or -1 if the topology is not known.
    *
    * @return number of unpaired directed edges
    */
   public int numUnpairedEdges() {
      return myTopologyKnown ? numUnpairedDarts : -1;
   }

   /**
    * Returns the number of vertices used by no triangle in the last
    * result, or -1 if the topology is not known.
    *
    * @return number of unused vertices
    */
   public int numUnusedVertices() {
      return myTopologyKnown ? numUnusedVertices : -1;
   }

   /**
    * Queries whether the last result is manifold. This is cheap when the
    * topology is known (see {@link #isTopologyKnown}).
    *
    * @return {@code true} if the last result is manifold
    */
   public boolean isManifold() {
      if (myMesh == null) {
         return false;
      }
      else if (myMesh.numFaces() == 0) {
         return true;
      }
      else if (myTopologyKnown &&
               numDuplicateDarts == 0 && numUnusedVertices == 0) {
         return true;
      }
      else {
         return myMesh.isManifold();
      }
   }

   /**
    * Queries whether the last result is closed. This is cheap when the
    * topology is known (see {@link #isTopologyKnown}).
    *
    * @return {@code true} if the last result is closed
    */
   public boolean isClosed() {
      if (myMesh == null) {
         return false;
      }
      else if (myMesh.numFaces() == 0) {
         return true;
      }
      else if (myTopologyKnown &&
               numDuplicateDarts == 0 && numUnusedVertices == 0) {
         return numUnpairedDarts == 0;
      }
      else {
         return myMesh.isClosed();
      }
   }

   private void clearResults() {
      numWeldFallbacks = 0;
      numRemainingBad = 0;
      numSheetClusters = 0;
      numSplitVertices = 0;
      myTopologyKnown = false;
      numDuplicateDarts = 0;
      numUnpairedDarts = 0;
      numUnusedVertices = 0;
      myMesh = null;
   }

   private double positionTol (Point3d[] pos, List<int[]> tris) {
      if (myPositionTol >= 0) {
         return myPositionTol;
      }
      double max = 0;
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            max = Math.max (max, pos[tri[k]].infinityNorm());
         }
      }
      return 2e-13*max;
   }

   /**
    * Builds a mesh from a triangle list. Equivalent to {@link
    * #build(Point3d[],List,boolean[]) build(pos,tris,null)}.
    *
    * @param pos vertex positions
    * @param tris triangles, as index triples into {@code pos}, oriented
    * counter-clockwise about their outward normals. The triples are
    * modified.
    * @return built mesh
    */
   public PolygonalMesh build (Point3d[] pos, List<int[]> tris) {
      return build (pos, tris, null);
   }

   /**
    * Builds a mesh from a triangle list. Unless reconditioning or topology
    * repair adds or merges vertices, the mesh vertices use the position
    * objects in {@code pos} by reference.
    *
    * @param pos vertex positions
    * @param tris triangles, as index triples into {@code pos}, oriented
    * counter-clockwise about their outward normals. The triples are
    * modified.
    * @param marked if not {@code null}, marks vertices (such as those on
    * the intersection contours of a CSG operation) to which reconditioning
    * is localized (see {@link MeshReconditioner#setMarkedVertices}).
    * Indexed like {@code pos}, and may be modified.
    * @return built mesh
    */
   public PolygonalMesh build (
      Point3d[] pos, List<int[]> tris, boolean[] marked) {

      clearResults();
      long tp = (CsgProfiler.enabled ? System.nanoTime() : 0);
      double posTol = positionTol (pos, tris);
      ArrayList<int[]> tlist = (tris instanceof ArrayList ?
         (ArrayList<int[]>)tris : new ArrayList<>(tris));
      if (myReconTol > 0 && myWeldFactor > 0) {
         tlist = weldShortEdges (tlist, pos, myWeldFactor*posTol, marked);
      }
      tp = CsgProfiler.mark (CsgProfiler.Phase.WELD, tp);
      // output vertex positions, with the triangles renumbered to index
      // them. Reconditioning is applied to these before the mesh is built.
      ArrayList<Point3d> outPos = new ArrayList<>();
      int[] newIdx = new int[pos.length];
      Arrays.fill (newIdx, -1);
      for (int[] tri : tlist) {
         for (int k=0; k<3; k++) {
            int gid = tri[k];
            if (newIdx[gid] == -1) {
               newIdx[gid] = outPos.size();
               outPos.add (pos[gid]);
            }
            tri[k] = newIdx[gid];
         }
      }
      boolean reconditioned = false;
      if (myReconTol <= 0 && myEpsilonFactor > 0) {
         // remove triangles made degenerate by round-off (e.g. CSG
         // intersection points that coincide under symbolic perturbation),
         // using a tolerance near the position tolerance
         MeshReconditioner recon =
            new MeshReconditioner (myEpsilonFactor*posTol);
         recon.recondition (outPos, tlist);
         reconditioned = true;
      }
      if (myReconTol > 0) {
         MeshReconditioner recon = new MeshReconditioner (myReconTol);
         recon.setCancelSheets (myCancelSheets);
         if (marked != null) {
            boolean[] outMarked = new boolean[outPos.size()];
            for (int gid=0; gid<newIdx.length; gid++) {
               if (newIdx[gid] != -1 && marked[gid]) {
                  outMarked[newIdx[gid]] = true;
               }
            }
            recon.setMarkedVertices (outMarked);
         }
         recon.setSimplifyMarkedVertices (mySimplify);
         CsgProfiler.inOutputRecon = true;
         recon.recondition (outPos, tlist);
         reconditioned = true;
         CsgProfiler.inOutputRecon = false;
         numRemainingBad = recon.numRemainingBad();
         numSheetClusters = recon.numSheetClusters();
         tp = CsgProfiler.mark (CsgProfiler.Phase.OUT_RECON, tp);
      }
      long ts = tp;
      if (myRepairTopology) {
         // exactly opposed triangle pairs (zero-volume pockets, which
         // reconditioning cannot remove when they are flat) are removed
         int ntris = tlist.size();
         DartTable darts = new DartTable (tlist);
         if (hasOpposedTriangles (tlist, outPos.size(), darts)) {
            tlist = removeOpposedTriangles (tlist, outPos.size());
         }
         tlist = removeDegenerateComponents (outPos, tlist, posTol);
         if (tlist.size() < ntris) {
            outPos = removeUnusedVertices (outPos, tlist);
            darts = new DartTable (tlist);
         }
         ts = CsgProfiler.mark (CsgProfiler.Phase.MB_CLEAN, ts);
         int[] topo = new int[2];
         numSplitVertices =
            splitNonManifoldVertices (outPos, tlist, darts, topo);
         numDuplicateDarts = topo[0];
         numUnpairedDarts = topo[1];
         boolean[] used = new boolean[outPos.size()];
         int nused = 0;
         for (int[] tri : tlist) {
            for (int k=0; k<3; k++) {
               if (!used[tri[k]]) {
                  used[tri[k]] = true;
                  nused++;
               }
            }
         }
         numUnusedVertices = outPos.size() - nused;
         myTopologyKnown = true;
         ts = CsgProfiler.mark (CsgProfiler.Phase.MB_SPLIT, ts);
         if (numSplitVertices > 0) {
            reconditioned = true; // positions are now shared
         }
      }
      // build the mesh. The positions (from pos) are used directly,
      // unless the mesh was reconditioned, which may share position objects
      // between vertices.
      PolygonalMesh mesh = new PolygonalMesh();
      for (Point3d p : outPos) {
         mesh.addVertex (reconditioned ? new Point3d (p) : p,
                         /*byReference=*/true);
      }
      for (int[] tri : tlist) {
         mesh.addFace (tri);
      }
      CsgProfiler.mark (CsgProfiler.Phase.MB_MESH, ts);
      CsgProfiler.mark (CsgProfiler.Phase.MESH_BUILD, tp);
      myMesh = mesh;
      return mesh;
   }

   /**
    * Removes connected components (by shared vertices) all of whose
    * triangles have an altitude {@code <= tol}: zero-volume pieces, such as
    * flat pockets of collinear vertices, that reconditioning cannot remove.
    */
   private static ArrayList<int[]> removeDegenerateComponents (
      ArrayList<Point3d> pos, ArrayList<int[]> tris, double tol) {
      Vector3d u = new Vector3d();
      Vector3d v = new Vector3d();
      Vector3d n = new Vector3d();
      boolean anyDegenerate = false;
      for (int[] tri : tris) {
         if (isDegenerate (pos, tri, tol, u, v, n)) {
            anyDegenerate = true;
            break;
         }
      }
      if (!anyDegenerate) {
         return tris;
      }
      int nv = pos.size();
      int[] parent = new int[nv];
      for (int i=0; i<nv; i++) {
         parent[i] = i;
      }
      for (int[] tri : tris) {
         int a = findRoot (parent, tri[0]);
         for (int k=1; k<3; k++) {
            int b = findRoot (parent, tri[k]);
            if (a != b) {
               parent[b] = a;
            }
         }
      }
      // a component is kept if any of its triangles is well conditioned
      boolean[] keep = new boolean[nv];
      for (int[] tri : tris) {
         int r = findRoot (parent, tri[0]);
         if (!keep[r] && !isDegenerate (pos, tri, tol, u, v, n)) {
            keep[r] = true;
         }
      }
      ArrayList<int[]> res = new ArrayList<>(tris.size());
      for (int[] tri : tris) {
         if (keep[findRoot (parent, tri[0])]) {
            res.add (tri);
         }
      }
      return res;
   }

   /**
    * Queries whether a triangle has an altitude {@code <= tol} (measured
    * relative to its longest edge). u, v and n are work vectors.
    */
   private static boolean isDegenerate (
      ArrayList<Point3d> pos, int[] tri, double tol,
      Vector3d u, Vector3d v, Vector3d n) {
      Point3d p0 = pos.get(tri[0]);
      Point3d p1 = pos.get(tri[1]);
      Point3d p2 = pos.get(tri[2]);
      u.sub (p1, p0);
      v.sub (p2, p0);
      n.cross (u, v);
      double lmax = Math.max (
         u.norm(), Math.max (v.norm(), p1.distance (p2)));
      return !(n.norm() > tol*lmax);
   }

   /**
    * Directed edges (darts) of a triangle list. Corner c = 3*t+k of
    * triangle t has outgoing edge (tris[t][k], tris[t][k+1]). For each
    * dart, the corners with that outgoing edge are chained in increasing
    * order, starting at {@link #first} and continuing through {@link
    * #next}. Uses open addressing on the dart keys.
    */
   private static class DartTable {
      long[] myKeys;
      int[] myHeads;     // first corner in each slot, or -1 if empty
      int[] next;        // next corner with the same dart, or -1
      int myShift;
      int numDuplicates; // corners whose dart occurs at an earlier corner

      DartTable (ArrayList<int[]> tris) {
         int nc = 3*tris.size();
         int logCap = 4;
         while ((1 << logCap) < 2*nc) {
            logCap++;
         }
         int cap = 1 << logCap;
         myShift = 64 - logCap;
         myKeys = new long[cap];
         myHeads = new int[cap];
         Arrays.fill (myHeads, -1);
         int[] tails = new int[cap];
         next = new int[nc];
         for (int t=0; t<tris.size(); t++) {
            int[] tri = tris.get(t);
            for (int k=0; k<3; k++) {
               int c = 3*t+k;
               int h = slot (dartKey (tri[k], tri[(k+1)%3]));
               next[c] = -1;
               if (myHeads[h] == -1) {
                  myHeads[h] = c;
               }
               else {
                  next[tails[h]] = c;
                  numDuplicates++;
               }
               tails[h] = c;
            }
         }
      }

      /**
       * Returns the slot of a key: the slot holding it, or else the empty
       * slot where it would go, in which case the key is stored there.
       */
      private int slot (long key) {
         // dart keys are scrambled by multiplication, so the high bits
         // are well mixed
         int mask = myHeads.length-1;
         int h = (int)(key >>> myShift);
         while (myHeads[h] != -1 && myKeys[h] != key) {
            h = (h+1) & mask;
         }
         myKeys[h] = key;
         return h;
      }

      /**
       * Returns the first corner whose outgoing edge is (tail, head), or
       * -1 if there is none.
       */
      int first (int tail, int head) {
         return myHeads[slot (dartKey (tail, head))];
      }
   }

   /**
    * Queries whether {@link #removeOpposedTriangles} would remove anything:
    * whether some pair of triangles has the same vertices with opposite
    * orientations.
    */
   private static boolean hasOpposedTriangles (
      ArrayList<int[]> tris, int nverts, DartTable darts) {
      if (nverts >= (1 << 21)) {
         return false; // matches removeOpposedTriangles
      }
      // an opposite of (a,b,c) contains the edge (b,a), with third vertex c
      for (int[] tri : tris) {
         for (int d=darts.first (tri[1], tri[0]); d!=-1; d=darts.next[d]) {
            if (tris.get(d/3)[(d%3+2)%3] == tri[2]) {
               return true;
            }
         }
      }
      return false;
   }

   /**
    * Returns the positions used by {@code tris}, renumbering the triangles
    * in place to index them.
    */
   private static ArrayList<Point3d> removeUnusedVertices (
      ArrayList<Point3d> pos, ArrayList<int[]> tris) {
      int[] newIdx = new int[pos.size()];
      Arrays.fill (newIdx, -1);
      ArrayList<Point3d> used = new ArrayList<>();
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            if (newIdx[tri[k]] == -1) {
               newIdx[tri[k]] = used.size();
               used.add (pos.get(tri[k]));
            }
            tri[k] = newIdx[tri[k]];
         }
      }
      return used;
   }

   /**
    * Splits vertices whose incident triangles form more than one fan (a
    * pinched vertex), so that each fan gets its own vertex. Fans are found
    * by pairing each directed edge (a,b) with an opposite edge (b,a); when
    * a directed edge occurs more than once, the pairing is arbitrary but
    * deterministic, and unpaired edges end fans. New vertices share the
    * position object of the original.
    *
    * Uses the darts of {@code tris}. If {@code topo} is not {@code null},
    * it returns the number of repeat occurrences of directed edges
    * (topo[0]) and the number of directed edges with no opposite
    * (topo[1]), counted before splitting. When topo[0] is 0, the pairing is unique, and
    * splitting keeps it (both corners of a pair lie in the same fans of
    * the edge's vertices), so that afterward every vertex has one fan:
    * the result is manifold, and closed if also topo[1] is 0.
    */
   private static int splitNonManifoldVertices (
      ArrayList<Point3d> outPos, ArrayList<int[]> tris, DartTable darts,
      int[] topo) {

      int ntris = tris.size();
      int nverts = outPos.size();
      // corner c = 3*t+k, at vertex tris[t][k]; its outgoing edge is
      // (tris[t][k], tris[t][k+1]). Pair outgoing edges with opposites.
      // opp[c] = corner whose outgoing edge is opposite to that of c
      int[] opp = new int[3*ntris];
      Arrays.fill (opp, -1);
      for (int t=0; t<ntris; t++) {
         int[] tri = tris.get(t);
         for (int k=0; k<3; k++) {
            int c = 3*t+k;
            if (opp[c] != -1) {
               continue;
            }
            for (int d=darts.first (tri[(k+1)%3], tri[k]); d!=-1;
                 d=darts.next[d]) {
               if (opp[d] == -1) {
                  opp[c] = d;
                  opp[d] = c;
                  break;
               }
            }
         }
      }
      if (topo != null) {
         int nunpaired = 0;
         for (int c=0; c<3*ntris; c++) {
            if (opp[c] == -1) {
               nunpaired++;
            }
         }
         topo[0] = darts.numDuplicates;
         topo[1] = nunpaired;
      }
      // Walk the fan of each corner. Around vertex v at corner c = (t,k),
      // the next corner is found by crossing the incoming edge of c
      // (tris[t][k-1], v), which is the outgoing edge of corner (t,k-1):
      // its opposite corner d = (s,j) has outgoing edge (v, ...), so d is
      // the next corner at v.
      boolean[] visited = new boolean[3*ntris];
      int[] fanCount = new int[nverts];
      int nadded = 0;
      int[] fan = new int[16];
      for (int c0=0; c0<3*ntris; c0++) {
         if (visited[c0]) {
            continue;
         }
         int v = tris.get(c0/3)[c0%3];
         // walk backward first to find the start of an open fan
         int start = c0;
         int c = c0;
         while (true) {
            int t = c/3, k = c%3;
            int d = opp[3*t+(k+2)%3];
            if (d == -1 || d == c0) {
               start = (d == -1 ? c : c0);
               break;
            }
            c = d;
            if (c == c0) {
               break;
            }
         }
         // walk forward from start, collecting corners
         int nfan = 0;
         c = start;
         while (c != -1 && !visited[c]) {
            visited[c] = true;
            if (nfan == fan.length) {
               fan = Arrays.copyOf (fan, 2*nfan);
            }
            fan[nfan++] = c;
            // outgoing edge of c is (v, b); its opposite corner (s,j) has
            // outgoing edge (b, v), so the next corner at v is (s,j+1)
            int d = opp[c];
            c = (d == -1 ? -1 : 3*(d/3)+(d%3+1)%3);
         }
         if (fanCount[v]++ > 0) {
            // additional fan: new vertex
            int nv = outPos.size();
            outPos.add (outPos.get(v));
            for (int i=0; i<nfan; i++) {
               tris.get(fan[i]/3)[fan[i]%3] = nv;
            }
            nadded++;
         }
      }
      return nadded;
   }

   /**
    * Welds the endpoints of triangle edges whose length is {@code <= tol},
    * which arise mainly from mips that are distinct only under symbolic
    * perturbation, and removes the triangles that collapse as a result.
    * Each endpoint is mapped to the smallest global id in its group, and
    * {@code isMip} is updated so that a representative is marked if any
    * member of its group is. Pairs of oppositely oriented triangles created
    * by welding (zero-thickness sheets) are removed (see {@link
    * #setWeldCancel}). Groups whose welding would create unmatched or
    * duplicated directed edges, or a non-manifold vertex, are not welded.
    * If the result still has more edge defects than the original, the
    * original triangles are returned.
    */
   private ArrayList<int[]> weldShortEdges (
      ArrayList<int[]> tris, Point3d[] pos, double tol, boolean[] isMip) {

      // short edges, as pairs of global ids
      ArrayList<int[]> shortEdges = new ArrayList<>();
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            int a = tri[k];
            int b = tri[(k+1)%3];
            if (a < b && pos[a].distance (pos[b]) <= tol) {
               shortEdges.add (new int[] { a, b });
            }
         }
      }
      if (shortEdges.size() == 0) {
         return tris;
      }
      // Weld clusters of vertices connected by short edges. Clusters whose
      // welding would create non-manifold vertices or edge defects are
      // excluded, and the remaining clusters are welded again, until no
      // defects are created.
      int[] parent = new int[pos.length];
      boolean[] excluded = new boolean[pos.length];
      ArrayList<int[]> welded = null;
      boolean changed = true;
      while (changed) {
         for (int i=0; i<parent.length; i++) {
            parent[i] = i;
         }
         boolean any = false;
         for (int[] e : shortEdges) {
            if (!excluded[e[0]] && !excluded[e[1]]) {
               int ra = findRoot (parent, e[0]);
               int rb = findRoot (parent, e[1]);
               if (ra != rb) {
                  parent[Math.max(ra,rb)] = Math.min(ra,rb);
                  any = true;
               }
            }
         }
         if (!any) {
            return tris;
         }
         welded = new ArrayList<>(tris.size());
         for (int[] tri : tris) {
            int a = findRoot (parent, tri[0]);
            int b = findRoot (parent, tri[1]);
            int c = findRoot (parent, tri[2]);
            if (a != b && b != c && c != a) {
               welded.add (new int[] { a, b, c });
            }
         }
         if (myWeldCancel) {
            welded = removeOpposedTriangles (welded, pos.length);
         }
         boolean[] badRep = findBadWeldReps (welded, parent);
         changed = false;
         for (int i=0; i<parent.length; i++) {
            if (parent[i] != i || badRep[i]) {
               int r = findRoot (parent, i);
               if (badRep[r]) {
                  excluded[i] = true;
                  changed = true;
               }
            }
         }
      }
      if (numEdgeDefects (welded) > numEdgeDefects (tris) ||
          !weldedVerticesAreManifold (welded, parent)) {
         numWeldFallbacks++;
         return tris;
      }
      if (isMip != null) {
         for (int gid=0; gid<parent.length; gid++) {
            if (isMip[gid]) {
               isMip[findRoot (parent, gid)] = true;
            }
         }
      }
      return welded;
   }

   /**
    * Removes pairs of triangles that have the same vertices but opposite
    * orientations, as are created when welding collapses a zero-thickness
    * sheet.
    */
   private static ArrayList<int[]> removeOpposedTriangles (
      ArrayList<int[]> tris, int nverts) {
      if (nverts >= (1 << 21)) {
         return tris;
      }
      LongHashMap<Integer> tmap = new LongHashMap<>();
      boolean[] removed = null;
      for (int i=0; i<tris.size(); i++) {
         int[] t = tris.get(i);
         // rotate so that the smallest index is first
         int k = (t[0] < t[1] ? (t[0] < t[2] ? 0 : 2) : (t[1] < t[2] ? 1 : 2));
         int a = t[k], b = t[(k+1)%3], c = t[(k+2)%3];
         long key = ((long)a << 42) | ((long)Math.min(b,c) << 21) | Math.max(b,c);
         key = (key << 1) | (b < c ? 1 : 0);
         long okey = key ^ 1;
         Integer j = tmap.get (okey);
         if (j != null) {
            if (removed == null) {
               removed = new boolean[tris.size()];
            }
            removed[i] = true;
            removed[j] = true;
            tmap.remove (okey);
         }
         else {
            tmap.put (key, i);
         }
      }
      if (removed == null) {
         return tris;
      }
      ArrayList<int[]> kept = new ArrayList<>(tris.size());
      for (int i=0; i<tris.size(); i++) {
         if (!removed[i]) {
            kept.add (tris.get(i));
         }
      }
      return kept;
   }

   /**
    * Finds the representatives of welded vertex clusters that have a
    * non-manifold neighborhood in {@code tris}, or are incident on a
    * duplicated or unmatched edge. Since only welded vertices change,
    * any defect created by welding involves such a representative.
    */
   private static boolean[] findBadWeldReps (
      ArrayList<int[]> tris, int[] parent) {
      boolean[] isRep = new boolean[parent.length];
      boolean[] bad = new boolean[parent.length];
      for (int i=0; i<parent.length; i++) {
         if (parent[i] != i) {
            isRep[findRoot (parent, i)] = true;
         }
      }
      // edge defects
      LongHashSet darts = new LongHashSet (3*tris.size());
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            int a = tri[k], b = tri[(k+1)%3];
            if (!darts.add (dartKey (a, b))) {
               if (isRep[a]) bad[a] = true;
               if (isRep[b]) bad[b] = true;
            }
         }
      }
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            int a = tri[k], b = tri[(k+1)%3];
            if (!darts.contains (dartKey (b, a))) {
               if (isRep[a]) bad[a] = true;
               if (isRep[b]) bad[b] = true;
            }
         }
      }
      // non-manifold neighborhoods: for each rep, the outer edges of its
      // incident triangles must form a single fan or cycle
      HashMap<Integer,HashMap<Integer,Integer>> links = new HashMap<>();
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            int v = tri[k];
            if (isRep[v] && !bad[v]) {
               HashMap<Integer,Integer> link = links.get (v);
               if (link == null) {
                  link = new HashMap<>();
                  links.put (v, link);
               }
               if (link.put (tri[(k+1)%3], tri[(k+2)%3]) != null) {
                  bad[v] = true; // repeated outer edge tail
               }
            }
         }
      }
      for (Map.Entry<Integer,HashMap<Integer,Integer>> entry :
              links.entrySet()) {
         int v = entry.getKey();
         if (bad[v]) {
            continue;
         }
         HashMap<Integer,Integer> link = entry.getValue();
         HashSet<Integer> heads = new HashSet<>(link.values());
         int start = link.keySet().iterator().next();
         for (int t : link.keySet()) {
            if (!heads.contains (t)) {
               start = t;
               break;
            }
         }
         int cnt = 0;
         int u = start;
         while (cnt <= link.size()) {
            Integer w = link.get (u);
            if (w == null) {
               break;
            }
            cnt++;
            u = w;
            if (u == start) {
               break;
            }
         }
         if (cnt != link.size()) {
            bad[v] = true;
         }
      }
      return bad;
   }

   private static boolean weldedVerticesAreManifold (
      ArrayList<int[]> tris, int[] parent) {
      // welded representatives: roots with other members
      boolean[] isRep = new boolean[parent.length];
      boolean any = false;
      for (int i=0; i<parent.length; i++) {
         if (parent[i] != i) {
            isRep[findRoot (parent, i)] = true;
            any = true;
         }
      }
      if (!any) {
         return true;
      }
      // for each rep, map each outer edge tail to its head
      HashMap<Integer,HashMap<Integer,Integer>> links = new HashMap<>();
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            int v = tri[k];
            if (isRep[v]) {
               HashMap<Integer,Integer> link = links.get (v);
               if (link == null) {
                  link = new HashMap<>();
                  links.put (v, link);
               }
               if (link.put (tri[(k+1)%3], tri[(k+2)%3]) != null) {
                  return false; // repeated outer edge tail
               }
            }
         }
      }
      for (HashMap<Integer,Integer> link : links.values()) {
         // start from a tail that is not a head, if any (open fan)
         HashSet<Integer> heads = new HashSet<>(link.values());
         int start = link.keySet().iterator().next();
         for (int t : link.keySet()) {
            if (!heads.contains (t)) {
               start = t;
               break;
            }
         }
         // follow the outer edges; all must be visited in one pass
         int cnt = 0;
         int u = start;
         while (cnt <= link.size()) {
            Integer w = link.get (u);
            if (w == null) {
               break;
            }
            cnt++;
            u = w;
            if (u == start) {
               break;
            }
         }
         if (cnt != link.size()) {
            return false;
         }
      }
      return true;
   }

   private static int findRoot (int[] parent, int i) {
      while (parent[i] != i) {
         parent[i] = parent[parent[i]];
         i = parent[i];
      }
      return i;
   }

   /**
    * Counts directed triangle edges that are duplicated or have no
    * matching opposite edge.
    */
   private static int numEdgeDefects (ArrayList<int[]> tris) {
      LongHashSet darts = new LongHashSet (3*tris.size());
      int ndefects = 0;
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            if (!darts.add (dartKey (tri[k], tri[(k+1)%3]))) {
               ndefects++;
            }
         }
      }
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            if (!darts.contains (dartKey (tri[(k+1)%3], tri[k]))) {
               ndefects++;
            }
         }
      }
      return ndefects;
   }
}
