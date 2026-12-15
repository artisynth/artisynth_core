/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import maspack.matrix.Point3d;
import maspack.matrix.Vector3d;
import maspack.util.LongHashMap;

/**
 * Removes zero-thickness "sheets" from a closed, manifold, triangular mesh.
 * A sheet consists of coplanar (within a tolerance) portions of the surface
 * that face in opposite directions and overlap, as can be produced by CSG
 * operations between meshes with coplanar faces.
 *
 * <p>Triangles are grouped into coplanar clusters, connected either by
 * edges (with the adjacent triangles either flat or folded back on each
 * other) or by overlapping with opposite orientation. Only clusters
 * containing both orientations are processed. For each such cluster, the
 * directed boundary edges are collected, split at boundary vertices that
 * lie on them (with the outside triangles split accordingly), and pairs of
 * opposite boundary edges are cancelled, so that the outside triangles
 * sharing them become directly adjacent. The remaining boundary edges form
 * loops, which are nested to determine the winding number of the regions
 * they bound. Regions with winding number +1 or -1 are triangulated with
 * the corresponding orientation, and those with winding number 0 are left
 * empty. The cluster's triangles are then replaced by the new
 * triangulation. No new vertices are created, and vertices are not moved.
 *
 * <p>A cluster is left unchanged if its regions cannot be determined
 * consistently (e.g., winding numbers other than -1, 0, 1), or if the new
 * triangulation would create duplicate edges.
 */
public class MeshSheetCanceller {

   private double myTol;

   // working data
   private Point3d[] myPos;
   private ArrayList<int[]> myTris;   // null entries are removed triangles
   private ArrayList<Vector3d> myNrms; // unit normals; null if degenerate
   // directed edge -> triangles. Normally each list has one entry, but
   // there may be more after welding, until sheets are removed.
   private HashMap<Long,ArrayList<Integer>> myDirEdges;
   private boolean myAllowDupEdges = false;
   private int[] myCluster;           // cluster id for each triangle
   private int myNumCancelled;        // clusters processed successfully
   private int myNumFailed;           // clusters left unchanged
   private int myNumSplits;
   private int myNumWelds;
   private int myNumVertexSplits;
   private HashSet<Integer> myInvalidVerts;
   private HashMap<Integer,Integer> myVertexOrigin = new HashMap<>();

   public MeshSheetCanceller (double tol) {
      myTol = tol;
   }

   public int numCancelled() {
      return myNumCancelled;
   }

   public int numFailed() {
      return myNumFailed;
   }

   public int numSplits() {
      return myNumSplits;
   }

   public int numWelds() {
      return myNumWelds;
   }

   // directed edge keys are scrambled (bijectively, by an odd constant) so
   // that Long hash codes, which xor the two halves, spread well
   private static final long KEY_SCRAMBLE = 0x9E3779B97F4A7C15L;
   private static final long KEY_UNSCRAMBLE = 0xf1de83e19937733dL;

   private static long dkey (int a, int b) {
      return ((((long)a) << 32) | (b & 0xffffffffL))*KEY_SCRAMBLE;
   }

   private static int keyTail (long key) {
      return (int)((key*KEY_UNSCRAMBLE) >>> 32);
   }

   private static int keyHead (long key) {
      return (int)(key*KEY_UNSCRAMBLE);
   }

   private static long ukey (int a, int b) {
      if (a > b) {
         int tmp = a; a = b; b = tmp;
      }
      return dkey (a, b);
   }

   private void putEdge (long key, int ti) {
      ArrayList<Integer> list = myDirEdges.get (key);
      if (list == null) {
         list = new ArrayList<>(1);
         myDirEdges.put (key, list);
      }
      list.add (ti);
   }

   private void removeEdge (long key, int ti) {
      ArrayList<Integer> list = myDirEdges.get (key);
      if (list != null) {
         list.remove ((Integer)ti);
         if (list.isEmpty()) {
            myDirEdges.remove (key);
         }
      }
   }

   private boolean hasEdge (int a, int b) {
      return myDirEdges.containsKey (dkey (a, b));
   }

   private ArrayList<Integer> edgeList (int a, int b) {
      ArrayList<Integer> list = myDirEdges.get (dkey (a, b));
      return list != null ? list : new ArrayList<Integer>(0);
   }

   /**
    * Returns the unique triangle containing directed edge (a,b) that is
    * inside (or outside) a given set, or null if there is no such unique
    * triangle.
    */
   private Integer edgeTri (int a, int b, HashSet<Integer> set, boolean in) {
      Integer found = null;
      for (int ti : edgeList (a, b)) {
         if (set.contains (ti) == in) {
            if (found != null) {
               return null;
            }
            found = ti;
         }
      }
      return found;
   }

   private boolean[] myMarked; // if non-null, restricts the quick check

   /**
    * Marks the vertices near which sheets may occur, such as vertices on
    * the intersection contours of a CSG operation. If set, the quick check
    * for sheets considers only triangles with a marked vertex. Indexed by
    * mesh vertex; ignored if its length differs from the number of
    * vertices.
    *
    * @param marked marked vertices, or {@code null} to consider all
    * triangles
    */
   public void setMarkedVertices (boolean[] marked) {
      myMarked = marked;
   }

   private boolean isCandidate (int[] tri) {
      return (myMarked == null ||
              myMarked[tri[0]] || myMarked[tri[1]] || myMarked[tri[2]]);
   }

   private boolean myChanged; // true if the triangles were changed

   /**
    * Returns true if the most recent call to {@code cancelSheets} changed
    * the mesh.
    */
   public boolean changed() {
      return myChanged;
   }

   /**
    * Cancels sheets in a triangular mesh. See {@link
    * #cancelSheets(ArrayList,ArrayList)}.
    *
    * @param mesh mesh to process
    * @return number of sheet clusters cancelled
    */
   public int cancelSheets (PolygonalMesh mesh) {
      if (!mesh.isTriangular()) {
         myChanged = false;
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
      int ncancelled = cancelSheets (pos, tris);
      if (myChanged) {
         mesh.clear();
         for (Point3d p : pos) {
            mesh.addVertex (p);
         }
         for (int[] tri : tris) {
            mesh.addFace (tri);
         }
      }
      return ncancelled;
   }

   /**
    * Cancels sheets in a triangle mesh given by vertex positions and
    * triangle vertex indices. If any changes are made, both lists are
    * replaced, with unused vertices removed; the position objects
    * themselves are not modified, and may be shared by the new list. The
    * mesh must be manifold (each directed edge used at most once);
    * otherwise it is left unchanged.
    *
    * @param pos vertex positions
    * @param tris triangle vertex indices
    * @return number of sheet clusters cancelled
    */
   public int cancelSheets (ArrayList<Point3d> pos, ArrayList<int[]> tris) {
      myChanged = false;
      myNumCancelled = 0;
      myNumFailed = 0;
      myNumSplits = 0;
      myNumWelds = 0;
      myNumVertexSplits = 0;
      if (myTol <= 0) {
         return 0;
      }
      if (myMarked != null && myMarked.length != pos.size()) {
         myMarked = null;
      }
      int numv = pos.size();
      // positions are referenced rather than copied, since they are not
      // modified
      myPos = pos.toArray (new Point3d[numv]);
      myTris = new ArrayList<>(tris.size());
      for (int[] tri : tris) {
         myTris.add (new int[] { tri[0], tri[1], tri[2] });
      }
      boolean gate = !useGate || hasSheetEvidence();
      if (!gate) {
         myPos = null;
         myTris = null;
         return 0;
      }
      myDirEdges = new HashMap<>();
      myAllowDupEdges = false;
      for (int ti=0; ti<myTris.size(); ti++) {
         if (!addTriEdges (ti)) {
            return 0; // non-manifold
         }
      }
      // First try welding all coincident vertices before removing sheets,
      // since sheets in different planes may share coincident vertices and
      // must then be welded together. If the result is not valid, restore
      // the mesh and process the clusters individually.
      ArrayList<int[]> saved = new ArrayList<>();
      for (int[] tri : myTris) {
         saved.add (tri.clone());
      }
      Point3d[] savedPos = myPos;
      boolean ok = false;
      // If the result is invalid, retry, excluding from welding the
      // vertices involved in the invalidity
      HashSet<Integer> exclude = new HashSet<>();
      for (int attempt=0; attempt<MAX_WELD_ATTEMPTS && !ok; attempt++) {
         if (attempt > 0) {
            restore (saved, savedPos);
         }
         myAllowDupEdges = true;
         int nw = weldCoincidentVertices (exclude);
         if (nw == 0) {
            break;
         }
         processAllClusters();
         splitPinchedVertices();
         myInvalidVerts = new HashSet<>();
         ok = isValid();
         if (!ok) {
            if (debug) {
               System.out.println (
                  "global weld result invalid; excluding "+myInvalidVerts);
            }
            int nex = exclude.size();
            for (int v : myInvalidVerts) {
               exclude.add (myVertexOrigin.getOrDefault (v, v));
            }
            if (exclude.size() == nex) {
               break;
            }
         }
      }
      if (!ok) {
         restore (saved, savedPos);
         myAllowDupEdges = false;
         processAllClusters();
      }
      if (myNumCancelled > 0 || myNumSplits > 0 || myNumWelds > 0) {
         rebuild (pos, tris);
         myChanged = true;
      }
      myPos = null;
      myTris = null;
      myNrms = null;
      myDirEdges = null;
      myCluster = null;
      return myNumCancelled;
   }

   private void restore (ArrayList<int[]> saved, Point3d[] savedPos) {
      myNumCancelled = 0;
      myNumFailed = 0;
      myNumSplits = 0;
      myNumWelds = 0;
      myNumVertexSplits = 0;
      myPos = savedPos;
      myVertexOrigin.clear();
      myTris = new ArrayList<>();
      for (int[] tri : saved) {
         myTris.add (tri.clone());
      }
      myDirEdges = new HashMap<>();
      for (int ti=0; ti<myTris.size(); ti++) {
         addTriEdges (ti);
      }
   }

   private void processAllClusters() {
      myNrms = new ArrayList<>();
      for (int ti=0; ti<myTris.size(); ti++) {
         myNrms.add (myTris.get(ti) != null ?
                     computeNormal (myTris.get(ti)) : null);
      }
      findClusters();
      processAllClustersInner();
   }

   // triangles added to each cluster during processAllClustersInner()
   private HashMap<Integer,ArrayList<Integer>> myAddedTris = null;

   private void processAllClustersInner() {
      myAddedTris = new HashMap<>();
      try {
         processAllClustersInner2();
      }
      finally {
         myAddedTris = null;
      }
   }

   private void processAllClustersInner2() {
      // collect clusters with both orientations
      HashMap<Integer,ArrayList<Integer>> clusters = new HashMap<>();
      for (int ti=0; ti<myTris.size(); ti++) {
         if (myTris.get(ti) == null) {
            continue;
         }
         ArrayList<Integer> list = clusters.get (myCluster[ti]);
         if (list == null) {
            list = new ArrayList<>();
            clusters.put (myCluster[ti], list);
         }
         list.add (ti);
      }
      ArrayList<Integer> cids = new ArrayList<>(clusters.keySet());
      java.util.Collections.sort (cids);
      for (int cid : cids) {
         ArrayList<Integer> tris = clusters.get (cid);
         if (tris.size() < 2) {
            continue;
         }
         Vector3d ref = referenceNormal (tris);
         if (ref == null) {
            continue;
         }
         boolean up = false, down = false;
         for (int ti : tris) {
            Vector3d n = myNrms.get(ti);
            if (n != null) {
               if (n.dot (ref) > 0) up = true; else down = true;
            }
         }
         if (up && down) {
            // triangles may have been split by earlier clusters; recollect.
            // Existing triangles keep their cluster ids, and new ones are
            // appended (with higher indices) to myAddedTris.
            ArrayList<Integer> current = new ArrayList<>();
            for (int ti : tris) {
               if (myTris.get(ti) != null) {
                  current.add (ti);
               }
            }
            ArrayList<Integer> added = myAddedTris.get (cid);
            if (added != null) {
               for (int ti : added) {
                  if (myTris.get(ti) != null && myCluster[ti] == cid) {
                     current.add (ti);
                  }
               }
            }
            if (processCluster (cid, current, ref)) {
               myNumCancelled++;
            }
            else {
               myNumFailed++;
            }
         }
      }
   }

   /**
    * Welds vertices that are within tolerance of each other and not joined
    * by an edge, replacing each group by its lowest-numbered member.
    * Duplicate directed edges may result. Returns the number of vertices
    * replaced.
    */
   private int weldCoincidentVertices (HashSet<Integer> exclude) {
      int numv = myPos.length;
      boolean[] used = new boolean[numv];
      for (int[] tri : myTris) {
         if (tri != null) {
            for (int vi : tri) used[vi] = true;
         }
      }
      Integer[] order = new Integer[numv];
      for (int i=0; i<numv; i++) {
         order[i] = i;
      }
      Arrays.sort (order, (i0, i1) -> Double.compare (myPos[i0].x, myPos[i1].x));
      int[] par = new int[numv];
      for (int i=0; i<numv; i++) {
         par[i] = i;
      }
      for (int i=0; i<numv; i++) {
         int u = order[i];
         if (!used[u]) continue;
         for (int j=i+1; j<numv; j++) {
            int v = order[j];
            if (myPos[v].x - myPos[u].x >= myTol) {
               break;
            }
            if (used[v] && myPos[u].distance (myPos[v]) < myTol) {
               int ru = ufind (par, u);
               int rv = ufind (par, v);
               if (ru != rv) {
                  par[Math.max(ru,rv)] = Math.min(ru,rv);
               }
            }
         }
      }
      // groups; skip groups with members joined by an edge
      HashMap<Integer,ArrayList<Integer>> groups = new HashMap<>();
      for (int i=0; i<numv; i++) {
         int r = ufind (par, i);
         if (r != i) {
            ArrayList<Integer> g = groups.get (r);
            if (g == null) {
               g = new ArrayList<>();
               g.add (r);
               groups.put (r, g);
            }
            g.add (i);
         }
      }
      int[] rep = new int[numv];
      for (int i=0; i<numv; i++) {
         rep[i] = i;
      }
      int nwelds = 0;
      // Groups may contain vertices joined by (zero-length) edges, in
      // which case triangles containing such edges become degenerate and
      // are removed, as with an edge collapse.
      for (ArrayList<Integer> g : groups.values()) {
         boolean excluded = false;
         for (int v : g) {
            if (exclude.contains (v)) {
               excluded = true;
            }
         }
         if (excluded) {
            continue;
         }
         for (int i=1; i<g.size(); i++) {
            rep[g.get(i)] = g.get(0);
            nwelds++;
         }
      }
      if (nwelds == 0) {
         return 0;
      }
      for (int ti=0; ti<myTris.size(); ti++) {
         int[] tri = myTris.get(ti);
         if (tri == null) continue;
         if (rep[tri[0]] != tri[0] || rep[tri[1]] != tri[1] ||
             rep[tri[2]] != tri[2]) {
            removeTriEdges (ti);
            int[] ntri = new int[] { rep[tri[0]], rep[tri[1]], rep[tri[2]] };
            if (ntri[0] == ntri[1] || ntri[1] == ntri[2] || ntri[2] == ntri[0]) {
               myTris.set (ti, null);
            }
            else {
               myTris.set (ti, ntri);
               addTriEdges (ti);
            }
         }
      }
      myNumWelds += nwelds;
      return nwelds;
   }

   /**
    * Splits vertices whose triangles form more than one closed fan (as can
    * result from welding vertices that are not on a sheet), giving each
    * additional fan a new (coincident) vertex. Vertices whose triangles do
    * not form closed fans are left unchanged.
    */
   private void splitPinchedVertices() {
      HashMap<Integer,HashMap<Integer,Integer>> fans = new HashMap<>();
      HashMap<Integer,HashMap<Integer,Integer>> fanTris = new HashMap<>();
      for (int ti=0; ti<myTris.size(); ti++) {
         int[] tri = myTris.get(ti);
         if (tri == null) continue;
         for (int k=0; k<3; k++) {
            int v = tri[k];
            HashMap<Integer,Integer> fan = fans.get (v);
            if (fan == null) {
               fan = new HashMap<>();
               fans.put (v, fan);
               fanTris.put (v, new HashMap<>());
            }
            if (fan.put (tri[(k+1)%3], tri[(k+2)%3]) != null) {
               fan.put (Integer.MIN_VALUE, 0); // mark as non-manifold
            }
            fanTris.get(v).put (tri[(k+1)%3], ti);
         }
      }
      ArrayList<Point3d> newPos = new ArrayList<>();
      for (int v : fans.keySet()) {
         HashMap<Integer,Integer> fan = fans.get (v);
         if (fan.containsKey (Integer.MIN_VALUE)) {
            continue;
         }
         // decompose into cycles
         HashSet<Integer> visited = new HashSet<>();
         ArrayList<ArrayList<Integer>> cycles = new ArrayList<>();
         boolean closed = true;
         for (int x0 : fan.keySet()) {
            if (visited.contains (x0)) continue;
            ArrayList<Integer> cycle = new ArrayList<>();
            int x = x0;
            do {
               visited.add (x);
               cycle.add (x);
               Integer y = fan.get (x);
               if (y == null) {
                  closed = false;
                  break;
               }
               x = y;
            }
            while (x != x0 && !visited.contains (x));
            if (x != x0) {
               closed = false;
            }
            cycles.add (cycle);
         }
         if (!closed || cycles.size() < 2) {
            continue;
         }
         for (int c=1; c<cycles.size(); c++) {
            int nv = myPos.length + newPos.size();
            newPos.add (new Point3d (myPos[v]));
            myVertexOrigin.put (nv, myVertexOrigin.getOrDefault (v, v));
            for (int x : cycles.get(c)) {
               int ti = fanTris.get(v).get(x);
               int[] tri = myTris.get(ti);
               removeTriEdges (ti);
               int[] ntri = tri.clone();
               for (int k=0; k<3; k++) {
                  if (ntri[k] == v) ntri[k] = nv;
               }
               myTris.set (ti, ntri);
               addTriEdges (ti);
            }
            myNumVertexSplits++;
         }
      }
      if (newPos.size() > 0) {
         Point3d[] pos = Arrays.copyOf (myPos, myPos.length+newPos.size());
         for (int i=0; i<newPos.size(); i++) {
            pos[myPos.length+i] = newPos.get(i);
         }
         myPos = pos;
      }
   }

   private String clusterStr (ArrayList<Integer> tris) {
      StringBuilder sb = new StringBuilder();
      for (int ti : tris) {
         sb.append (" " + (ti < myCluster.length ? myCluster[ti] : -1) +
                    Arrays.toString (myTris.get(ti)));
      }
      return sb.toString();
   }

   private static int ufind (int[] par, int i) {
      while (par[i] != i) {
         par[i] = par[par[i]];
         i = par[i];
      }
      return i;
   }

   /**
    * Checks that the mesh is closed and manifold: each directed edge is
    * used by exactly one triangle and has an opposite, triangles have
    * distinct vertices, and each vertex has a single closed fan.
    */
   private boolean isValid() {
      // If myInvalidVerts is set, all invalid vertices are collected, so
      // that they can be excluded from welding in a single retry;
      // otherwise the check returns at the first failure.
      boolean collect = (myInvalidVerts != null);
      boolean valid = true;
      for (long key : myDirEdges.keySet()) {
         int a = keyTail (key);
         int b = keyHead (key);
         if (myDirEdges.get(key).size() != 1) {
            if (debug) System.out.println (
               "  invalid: edge "+a+"->"+b+" used "+myDirEdges.get(key).size()+
               " times, tris "+myDirEdges.get(key)+" clusters "+
               clusterStr (myDirEdges.get(key)));
            if (!collect) return false;
            myInvalidVerts.add (a);
            myInvalidVerts.add (b);
            valid = false;
         }
         else if (!hasEdge (b, a)) {
            if (debug) System.out.println (
               "  invalid: edge "+a+"->"+b+" has no opposite");
            if (!collect) return false;
            myInvalidVerts.add (a);
            myInvalidVerts.add (b);
            valid = false;
         }
      }
      HashMap<Integer,HashMap<Integer,Integer>> fans = new HashMap<>();
      HashSet<Integer> badFans = new HashSet<>();
      for (int[] tri : myTris) {
         if (tri == null) continue;
         if (tri[0] == tri[1] || tri[1] == tri[2] || tri[2] == tri[0]) {
            if (!collect) return false;
            for (int k=0; k<3; k++) myInvalidVerts.add (tri[k]);
            valid = false;
            continue;
         }
         for (int k=0; k<3; k++) {
            HashMap<Integer,Integer> fan = fans.get (tri[k]);
            if (fan == null) {
               fan = new HashMap<>();
               fans.put (tri[k], fan);
            }
            if (fan.put (tri[(k+1)%3], tri[(k+2)%3]) != null) {
               if (!collect) return false;
               myInvalidVerts.add (tri[k]);
               badFans.add (tri[k]);
               valid = false;
            }
         }
      }
      for (int v : fans.keySet()) {
         if (badFans.contains (v)) continue;
         HashMap<Integer,Integer> fan = fans.get (v);
         int start = fan.keySet().iterator().next();
         int x = start;
         int cnt = 0;
         boolean ok = true;
         do {
            Integer y = fan.get (x);
            if (y == null) {
               ok = false;
               break;
            }
            x = y;
            cnt++;
         }
         while (x != start && cnt <= fan.size());
         if (!ok || cnt != fan.size()) {
            if (debug && ok) System.out.println ("  invalid: vertex fan");
            if (!collect) return false;
            myInvalidVerts.add (v);
            valid = false;
         }
      }
      return valid;
   }

   public static boolean debug = false;

   private double tetVolume (int[] tri) {
      Point3d p0 = myPos[tri[0]], p1 = myPos[tri[1]], p2 = myPos[tri[2]];
      return (p0.x*(p1.y*p2.z-p1.z*p2.y) - p0.y*(p1.x*p2.z-p1.z*p2.x) +
              p0.z*(p1.x*p2.y-p1.y*p2.x))/6;
   }

   /**
    * Adds the edges of a triangle to the edge map. Returns false if any of
    * them was already present.
    */
   private boolean addTriEdges (int ti) {
      int[] tri = myTris.get(ti);
      boolean ok = true;
      for (int k=0; k<3; k++) {
         long key = dkey (tri[k], tri[(k+1)%3]);
         if (myDirEdges.containsKey (key)) {
            ok = false;
         }
         putEdge (key, ti);
      }
      return ok;
   }

   private void removeTriEdges (int ti) {
      int[] tri = myTris.get(ti);
      for (int k=0; k<3; k++) {
         removeEdge (dkey (tri[k], tri[(k+1)%3]), ti);
      }
   }

   // undo log: each entry is {ti, oldTri (null if added), oldCluster}
   private ArrayList<Object[]> myUndo = null;

   private void beginTransaction() {
      myUndo = new ArrayList<>();
   }

   private void endTransaction() {
      myUndo = null;
   }

   private void rollback() {
      for (int i=myUndo.size()-1; i>=0; i--) {
         Object[] entry = myUndo.get(i);
         int ti = (Integer)entry[0];
         int[] old = (int[])entry[1];
         if (myTris.get(ti) != null) {
            removeTriEdges (ti);
         }
         myTris.set (ti, old);
         if (old != null) {
            myNrms.set (ti, computeNormal (old));
            myCluster[ti] = (Integer)entry[2];
            for (int k=0; k<3; k++) {
               putEdge (dkey (old[k], old[(k+1)%3]), ti);
            }
         }
         else {
            myNrms.set (ti, null);
         }
      }
      myUndo = null;
   }

   private void logChange (int ti) {
      if (myUndo != null) {
         int[] old = myTris.get(ti);
         myUndo.add (new Object[] {
               ti, old != null ? old.clone() : null, myCluster[ti] });
      }
   }

   /**
    * Replaces the vertices of an existing triangle. Returns false (leaving
    * the triangle unchanged) if this would create a repeated vertex or a
    * duplicate directed edge.
    */
   private boolean relabelTri (int ti, int[] tri) {
      if (tri[0] == tri[1] || tri[1] == tri[2] || tri[2] == tri[0]) {
         return false;
      }
      removeTriEdges (ti);
      if (!myAllowDupEdges) {
         for (int k=0; k<3; k++) {
            if (myDirEdges.containsKey (dkey (tri[k], tri[(k+1)%3]))) {
               addTriEdges (ti);
               return false;
            }
         }
      }
      logChange (ti);
      myTris.set (ti, tri);
      myNrms.set (ti, computeNormal (tri));
      addTriEdges (ti);
      return true;
   }

   private int addTri (int[] tri, int cid) {
      int ti = myTris.size();
      myTris.add (tri);
      myNrms.add (computeNormal (tri));
      if (ti >= myCluster.length) {
         myCluster = Arrays.copyOf (myCluster, 2*ti+1);
      }
      myCluster[ti] = cid;
      if (myAddedTris != null) {
         myAddedTris.computeIfAbsent (cid, k -> new ArrayList<>()).add (ti);
      }
      for (int k=0; k<3; k++) {
         putEdge (dkey (tri[k], tri[(k+1)%3]), ti);
      }
      if (myUndo != null) {
         myUndo.add (new Object[] { ti, null, cid });
      }
      return ti;
   }

   private void removeTri (int ti) {
      logChange (ti);
      removeTriEdges (ti);
      myTris.set (ti, null);
      myNrms.set (ti, null);
   }

   private void rebuild (ArrayList<Point3d> pos, ArrayList<int[]> tris) {
      int numv = myPos.length;
      int[] newIdx = new int[numv];
      Arrays.fill (newIdx, -1);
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
      pos.clear();
      pos.addAll (pnts);
      tris.clear();
      tris.addAll (faces);
   }

   /* ---- geometry ---- */

   // enables the quick check for sheet evidence; disable for testing
   static boolean useGate = true;
   private static final int MAX_WELD_ATTEMPTS = 10;

   // altitude, relative to the tolerance, above which a triangle's normal
   // is considered reliable for detecting sheets
   private static final double RELIABLE_ALT = 1000;
   // grid spacing used to bucket reliable triangle normals
   private static final double NORMAL_GRID = 0.01;

   /**
    * Quick check for evidence of sheets, used to avoid the full (and much
    * more expensive) cluster analysis for meshes that have none. Only
    * triangles whose normals are reliable (altitude at least RELIABLE_ALT
    * times the tolerance) are considered. Evidence consists of either an
    * edge where two such triangles fold back onto each other to within
    * tolerance of a common plane, or two such
    * triangles that face in opposite directions, lie within tolerance of a
    * common plane, and overlap.
    */
   private boolean hasSheetEvidence () {
      if (hasCoincidentVertices()) {
         // welding may still be possible
         return true;
      }
      int ntris = myTris.size();
      Vector3d[] nrms = new Vector3d[ntris];
      double minAlt = RELIABLE_ALT*myTol;
      for (int ti=0; ti<ntris; ti++) {
         int[] tri = myTris.get(ti);
         if (!isCandidate (tri)) {
            continue; // nrms[ti] stays null
         }
         Point3d p0 = myPos[tri[0]];
         Point3d p1 = myPos[tri[1]];
         Point3d p2 = myPos[tri[2]];
         Vector3d n = new Vector3d();
         Vector3d u = new Vector3d();
         Vector3d v = new Vector3d();
         u.sub (p1, p0);
         v.sub (p2, p0);
         n.cross (u, v);
         double lmax = Math.max (
            p0.distance(p1), Math.max (p1.distance(p2), p2.distance(p0)));
         if (lmax > 0 && n.norm()/lmax >= minAlt) {
            n.normalize();
            nrms[ti] = n;
         }
      }
      // fold edges. Triangles with reliable normals are found for each
      // vertex (in compressed row form), so that the triangle opposite
      // each edge can be found.
      int numv = myPos.length;
      int[] vtxOff = new int[numv+1];
      for (int ti=0; ti<ntris; ti++) {
         if (nrms[ti] != null) {
            for (int v : myTris.get(ti)) {
               vtxOff[v+1]++;
            }
         }
      }
      for (int v=0; v<numv; v++) {
         vtxOff[v+1] += vtxOff[v];
      }
      int[] vtxTris = new int[vtxOff[numv]];
      int[] fill = Arrays.copyOf (vtxOff, numv);
      for (int ti=0; ti<ntris; ti++) {
         if (nrms[ti] != null) {
            for (int v : myTris.get(ti)) {
               vtxTris[fill[v]++] = ti;
            }
         }
      }
      for (int ti=0; ti<ntris; ti++) {
         if (nrms[ti] == null) {
            continue;
         }
         int[] tri = myTris.get(ti);
         for (int k=0; k<3; k++) {
            int a = tri[k];
            int b = tri[(k+1)%3];
            // find a triangle with directed edge (b,a)
            int opp = -1;
            for (int j=vtxOff[b]; j<vtxOff[b+1] && opp == -1; j++) {
               int[] tj = myTris.get(vtxTris[j]);
               for (int m=0; m<3; m++) {
                  if (tj[m] == b && tj[(m+1)%3] == a) {
                     opp = vtxTris[j];
                     break;
                  }
               }
            }
            if (opp != -1) {
               int si = opp;
               // the fold must be flat to within tolerance, since sharp
               // but genuine wedges are common in CSG results
               if (si < ti && nrms[si] != null &&
                   nrms[si].dot (nrms[ti]) < -0.9 &&
                   nearPlane (myTris.get(si), nrms[ti],
                              myPos[myTris.get(ti)[0]])) {
                  return true;
               }
            }
         }
      }
      // opposite-facing overlaps: bucket canonical normals on a grid over
      // the faces of a cube, then compare triangles in neighboring buckets
      LongHashMap<ArrayList<Integer>> buckets = new LongHashMap<>();
      int[] sgn = new int[ntris];
      Vector3d cn = new Vector3d();
      for (int ti=0; ti<ntris; ti++) {
         Vector3d n = nrms[ti];
         if (n == null) {
            continue;
         }
         int ax = n.maxAbsIndex();
         sgn[ti] = n.get(ax) >= 0 ? 1 : -1;
         cn.scale (sgn[ti], n);
         // add to each cube face whose axis is nearly dominant, so that
         // nearby normals always share a face
         double nmax = Math.abs (n.get(ax));
         for (int a=0; a<3; a++) {
            if (Math.abs (cn.get(a)) >= nmax-NORMAL_GRID) {
               double s = cn.get(a) >= 0 ? 1 : -1;
               int iu = (int)Math.floor (s*cn.get((a+1)%3)/NORMAL_GRID);
               int iv = (int)Math.floor (s*cn.get((a+2)%3)/NORMAL_GRID);
               long key = (((long)a*100000+ (s>0?0:50000) + iu+20000)*100000
                           + iv+20000);
               ArrayList<Integer> list = buckets.get (key);
               if (list == null) {
                  list = new ArrayList<>();
                  buckets.put (key, list);
               }
               list.add (ti);
            }
         }
      }
      Point3d c = new Point3d();
      for (long key : buckets.keys()) {
         ArrayList<Integer> list = buckets.get (key);
         // collect bucket and its neighbors
         long iv0 = key % 100000;
         long rest = key / 100000;
         long iu0 = rest % 100000;
         long base = rest / 100000;
         ArrayList<Integer> nbrs = new ArrayList<>();
         for (int du=-1; du<=1; du++) {
            for (int dv=-1; dv<=1; dv++) {
               ArrayList<Integer> nl = buckets.get (
                  (base*100000 + iu0+du)*100000 + iv0+dv);
               if (nl != null) {
                  nbrs.addAll (nl);
               }
            }
         }
         boolean hasPos = false, hasNeg = false;
         for (int si : nbrs) {
            if (sgn[si] > 0) hasPos = true; else hasNeg = true;
         }
         if (!hasPos || !hasNeg) {
            continue;
         }
         // sort neighbors by offset along a common normal nb. For coplanar
         // overlapping triangles i, j, offsets differ by at most 2 tol +
         // |nb-n| (ri+rj), where |nb-n| < OFFSET_SLOPE since all normals
         // lie in neighboring buckets. To keep the search windows small,
         // neighbors are grouped by the binary exponent of their radius.
         Vector3d nb = new Vector3d();
         nb.scale (sgn[list.get(0)], nrms[list.get(0)]);
         HashMap<Integer,ArrayList<double[]>> levels = new HashMap<>();
         HashMap<Integer,double[]> info = new HashMap<>();
         for (int si : nbrs) {
            double[] inf = centroidInfo (si, nb);
            info.put (si, inf);
            // key combines sign and radius exponent
            int e = 2*(Math.getExponent (Math.max (inf[4], Double.MIN_NORMAL))
                       + 2000) + (sgn[si] > 0 ? 1 : 0);
            ArrayList<double[]> lev = levels.get (e);
            if (lev == null) {
               lev = new ArrayList<>();
               levels.put (e, lev);
            }
            lev.add (new double[] { inf[3], si });
         }
         for (ArrayList<double[]> lev : levels.values()) {
            lev.sort ((a0, a1) -> Double.compare (a0[0], a1[0]));
         }
         for (int ti : list) {
            double[] it = info.get (ti);
            for (int e : levels.keySet()) {
               if ((e & 1) == (sgn[ti] > 0 ? 1 : 0)) {
                  continue; // same sign
               }
               ArrayList<double[]> lev = levels.get (e);
               double rbnd = Math.scalb (2.0, (e >> 1) - 2000);
               double w = 2*myTol + OFFSET_SLOPE*(it[4] + rbnd);
               int k = lowerBound (lev, it[3]-w);
               for ( ; k<lev.size() && lev.get(k)[0] <= it[3]+w; k++) {
                  int si = (int)lev.get(k)[1];
                  if (sgn[si] == sgn[ti] ||
                      nrms[si].dot (nrms[ti]) > -0.9) {
                     continue;
                  }
                  double[] is = info.get (si);
                  double dx = it[0]-is[0], dy = it[1]-is[1], dz = it[2]-is[2];
                  double rr = it[4] + is[4] + 2*myTol;
                  if (dx*dx + dy*dy + dz*dz > rr*rr) {
                     continue;
                  }
                  if (nearPlane (
                         myTris.get(si), nrms[ti], myPos[myTris.get(ti)[0]]) &&
                      overlapsRaw (ti, si, nrms[ti])) {
                     return true;
                  }
               }
            }
         }
      }
      return false;
   }

   // bound on the difference between the normal of a bucket group and
   // that of any triangle in it
   // (neighbor buckets span 2 grid cells per axis, and reliable normals
   // are accurate to within 2/RELIABLE_ALT)
   private static final double OFFSET_SLOPE =
      3*NORMAL_GRID + 4/RELIABLE_ALT;

   /**
    * Returns centroid (x, y, z), offset of the centroid along nrm, and the
    * maximum distance from the centroid to the vertices.
    */
   private double[] centroidInfo (int ti, Vector3d nrm) {
      int[] tri = myTris.get(ti);
      Point3d c = new Point3d();
      for (int vi : tri) {
         c.add (myPos[vi]);
      }
      c.scale (1/3.0);
      double r = 0;
      for (int vi : tri) {
         r = Math.max (r, c.distance (myPos[vi]));
      }
      return new double[] { c.x, c.y, c.z, nrm.dot (c), r };
   }

   private static int lowerBound (ArrayList<double[]> lev, double x) {
      int lo = 0, hi = lev.size();
      while (lo < hi) {
         int mid = (lo+hi) >>> 1;
         if (lev.get(mid)[0] < x) lo = mid+1; else hi = mid;
      }
      return lo;
   }

   /**
    * Returns true if two vertices used by triangles lie within tolerance of
    * each other, in which case {@link #weldCoincidentVertices} may apply.
    */
   private boolean hasCoincidentVertices() {
      int numv = myPos.length;
      boolean[] used = new boolean[numv];
      int nused = 0;
      for (int[] tri : myTris) {
         if (!isCandidate (tri)) {
            continue;
         }
         for (int vi : tri) {
            if (!used[vi]) {
               used[vi] = true;
               nused++;
            }
         }
      }
      double[] xs = new double[nused];
      int[] idx = new int[nused];
      int k = 0;
      for (int vi=0; vi<numv; vi++) {
         if (used[vi]) {
            xs[k] = myPos[vi].x;
            idx[k++] = vi;
         }
      }
      Integer[] order = new Integer[nused];
      for (int i=0; i<nused; i++) {
         order[i] = i;
      }
      Arrays.sort (order, (i0, i1) -> Double.compare (xs[i0], xs[i1]));
      for (int i=0; i<nused; i++) {
         Point3d pu = myPos[idx[order[i]]];
         for (int j=i+1; j<nused; j++) {
            Point3d pv = myPos[idx[order[j]]];
            if (pv.x - pu.x >= myTol) {
               break;
            }
            if (pu.distance (pv) < myTol) {
               return true;
            }
         }
      }
      return false;
   }

   private boolean nearPlane (int[] tri, Vector3d nrm, Point3d p0) {
      Vector3d d = new Vector3d();
      for (int vi : tri) {
         d.sub (myPos[vi], p0);
         if (Math.abs (nrm.dot (d)) > 2*myTol) {
            return false;
         }
      }
      return true;
   }

   private boolean overlapsRaw (int ti, int si, Vector3d nrm) {
      Frame2d frame = new Frame2d (nrm);
      double[][] pt = new double[3][];
      double[][] ps = new double[3][];
      int[] tt = myTris.get(ti);
      int[] ts = myTris.get(si);
      for (int k=0; k<3; k++) {
         pt[k] = frame.project (myPos[tt[k]]);
         ps[k] = frame.project (myPos[ts[k]]);
      }
      return !separated (pt, ps) && !separated (ps, pt);
   }

   private Vector3d computeNormal (int[] tri) {
      Point3d p0 = myPos[tri[0]];
      Point3d p1 = myPos[tri[1]];
      Point3d p2 = myPos[tri[2]];
      Vector3d u = new Vector3d();
      Vector3d v = new Vector3d();
      Vector3d n = new Vector3d();
      u.sub (p1, p0);
      v.sub (p2, p0);
      n.cross (u, v);
      double lmax = Math.max (
         p0.distance(p1), Math.max (p1.distance(p2), p2.distance(p0)));
      // degenerate if the smallest altitude is below the tolerance
      if (lmax == 0 || n.norm()/lmax < myTol) {
         return null;
      }
      n.normalize();
      return n;
   }

   private double planeDistance (int vi, int ti) {
      Vector3d n = myNrms.get(ti);
      Vector3d d = new Vector3d();
      d.sub (myPos[vi], myPos[myTris.get(ti)[0]]);
      return Math.abs (n.dot (d));
   }

   private boolean verticesOnPlane (int[] tri, int ti) {
      for (int vi : tri) {
         if (planeDistance (vi, ti) > myTol) {
            return false;
         }
      }
      return true;
   }

   private Vector3d referenceNormal (ArrayList<Integer> tris) {
      double amax = -1;
      Vector3d ref = null;
      for (int ti : tris) {
         Vector3d n = myNrms.get(ti);
         if (n != null) {
            double a = area (myTris.get(ti));
            if (a > amax) {
               amax = a;
               ref = n;
            }
         }
      }
      return ref;
   }

   private double area (int[] tri) {
      Vector3d u = new Vector3d();
      Vector3d v = new Vector3d();
      u.sub (myPos[tri[1]], myPos[tri[0]]);
      v.sub (myPos[tri[2]], myPos[tri[0]]);
      Vector3d n = new Vector3d();
      n.cross (u, v);
      return n.norm()/2;
   }

   /* ---- clustering ---- */

   private int[] myParent;

   private int find (int i) {
      while (myParent[i] != i) {
         myParent[i] = myParent[myParent[i]];
         i = myParent[i];
      }
      return i;
   }

   private void union (int i, int j) {
      int ri = find (i);
      int rj = find (j);
      if (ri != rj) {
         if (ri < rj) {
            myParent[rj] = ri;
         }
         else {
            myParent[ri] = rj;
         }
      }
   }

   /**
    * Groups triangles into coplanar clusters. Clusters are grown from seed
    * triangles, taken in order of decreasing area, using the seed's plane
    * as a fixed reference: a triangle is added if all its vertices lie
    * within tolerance of the reference plane, and it either shares an
    * edge with a triangle in the cluster or overlaps one with opposite
    * orientation. Using a fixed reference plane prevents clusters from
    * drifting away from planarity through chains of small triangles.
    */
   private void findClusters() {
      int ntris = myTris.size();
      myCluster = new int[ntris];
      Arrays.fill (myCluster, -1);
      int[][] opp = findOppositeOverlaps();

      Integer[] order = new Integer[ntris];
      double[] areas = new double[ntris];
      for (int ti=0; ti<ntris; ti++) {
         order[ti] = ti;
         areas[ti] = (myTris.get(ti) != null && myNrms.get(ti) != null) ?
            area (myTris.get(ti)) : -1;
      }
      Arrays.sort (order, (i0, i1) -> Double.compare (areas[i1], areas[i0]));
      ArrayList<Integer> queue = new ArrayList<>();
      for (int seed : order) {
         if (areas[seed] < 0 || myCluster[seed] != -1) {
            continue;
         }
         Vector3d nrm = myNrms.get(seed);
         Point3d p0 = myPos[myTris.get(seed)[0]];
         myCluster[seed] = seed;
         queue.clear();
         queue.add (seed);
         for (int qi=0; qi<queue.size(); qi++) {
            int ti = queue.get(qi);
            int[] tri = myTris.get(ti);
            // edge neighbors
            for (int k=0; k<3; k++) {
               for (int si : edgeList (tri[(k+1)%3], tri[k])) {
                  if (myCluster[si] == -1 &&
                      onPlane (myTris.get(si), nrm, p0)) {
                     myCluster[si] = seed;
                     queue.add (si);
                  }
               }
            }
            // overlapping opposite-facing triangles
            if (opp[ti] != null) {
               for (int si : opp[ti]) {
                  if (myCluster[si] == -1 &&
                      onPlane (myTris.get(si), nrm, p0)) {
                     myCluster[si] = seed;
                     queue.add (si);
                  }
               }
            }
         }
      }
      for (int ti=0; ti<ntris; ti++) {
         if (myCluster[ti] == -1) {
            myCluster[ti] = ti;
         }
      }
   }

   /**
    * For each triangle ti, finds the triangles si with opposite-facing
    * normals that overlap it (as determined by {@code trianglesOverlap(ti,
    * si)}) and whose bounding boxes, expanded by 2 tol, intersect. The
    * candidate pairs are found using a uniform grid. Returns, for each
    * triangle, the array of such triangles, or null if there are none.
    */
   private int[][] findOppositeOverlaps() {
      int ntris = myTris.size();
      int[][] opp = new int[ntris][];
      double[][] boxes = new double[ntris][];
      double[] nrms = new double[3*ntris];
      double m = 2*myTol;
      double[] gmin = new double[] {
         Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
      double[] gmax = new double[] {
         -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
      double sum = 0;
      int cnt = 0;
      for (int ti=0; ti<ntris; ti++) {
         int[] tri = myTris.get(ti);
         if (tri == null || myNrms.get(ti) == null) {
            continue;
         }
         double[] box = new double[6];
         for (int j=0; j<3; j++) {
            box[j] = Double.MAX_VALUE;
            box[j+3] = -Double.MAX_VALUE;
         }
         for (int vi : tri) {
            Point3d p = myPos[vi];
            for (int j=0; j<3; j++) {
               double x = p.get(j);
               if (x < box[j]) box[j] = x;
               if (x > box[j+3]) box[j+3] = x;
            }
         }
         double ext = 0;
         for (int j=0; j<3; j++) {
            box[j] -= m;
            box[j+3] += m;
            ext = Math.max (ext, box[j+3]-box[j]);
            gmin[j] = Math.min (gmin[j], box[j]);
            gmax[j] = Math.max (gmax[j], box[j+3]);
         }
         boxes[ti] = box;
         Vector3d nrm = myNrms.get(ti);
         nrms[3*ti] = nrm.x;
         nrms[3*ti+1] = nrm.y;
         nrms[3*ti+2] = nrm.z;
         sum += ext;
         cnt++;
      }
      if (cnt < 2) {
         return opp;
      }
      // cell size: mean box extent, enlarged if needed so that cell
      // indices fit in 21 bits
      double h = sum/cnt;
      for (int j=0; j<3; j++) {
         h = Math.max (h, (gmax[j]-gmin[j])/((1<<21)-2));
      }
      // bucket triangles by cell, as linked lists keyed by cell
      HashMap<Long,Integer> heads = new HashMap<>();
      int[] next = new int[8*cnt];
      int[] vals = new int[8*cnt];
      int nent = 0;
      int[] lo = new int[3], hi = new int[3];
      for (int ti=0; ti<ntris; ti++) {
         double[] box = boxes[ti];
         if (box == null) {
            continue;
         }
         for (int j=0; j<3; j++) {
            lo[j] = (int)((box[j]-gmin[j])/h);
            hi[j] = (int)((box[j+3]-gmin[j])/h);
         }
         for (int i=lo[0]; i<=hi[0]; i++) {
            for (int j=lo[1]; j<=hi[1]; j++) {
               for (int k=lo[2]; k<=hi[2]; k++) {
                  long key = ((long)i<<42) | ((long)j<<21) | k;
                  if (nent == vals.length) {
                     vals = Arrays.copyOf (vals, 2*nent);
                     next = Arrays.copyOf (next, 2*nent);
                  }
                  Integer head = heads.get (key);
                  next[nent] = (head == null ? -1 : head);
                  vals[nent] = ti;
                  heads.put (key, nent++);
               }
            }
         }
      }
      // test each candidate pair once, in the cell containing the lower
      // corner of the intersection of the two boxes
      ArrayList<ArrayList<Integer>> lists = new ArrayList<>();
      int[] listIdx = new int[ntris];
      Arrays.fill (listIdx, -1);
      for (Map.Entry<Long,Integer> e : heads.entrySet()) {
         long key = e.getKey();
         int ci = (int)(key>>>42), cj = (int)((key>>>21)&0x1fffff),
            ck = (int)(key&0x1fffff);
         for (int ea=e.getValue(); ea!=-1; ea=next[ea]) {
            int a = vals[ea];
            double[] ba = boxes[a];
            double nax = nrms[3*a], nay = nrms[3*a+1], naz = nrms[3*a+2];
            for (int eb=next[ea]; eb!=-1; eb=next[eb]) {
               int b = vals[eb];
               if (nax*nrms[3*b]+nay*nrms[3*b+1]+naz*nrms[3*b+2] > 0) {
                  continue;
               }
               double[] bb = boxes[b];
               boolean disjoint = false;
               for (int j=0; j<3 && !disjoint; j++) {
                  disjoint = (ba[j] > bb[j+3] || bb[j] > ba[j+3]);
               }
               if (disjoint ||
                   (int)((Math.max(ba[0],bb[0])-gmin[0])/h) != ci ||
                   (int)((Math.max(ba[1],bb[1])-gmin[1])/h) != cj ||
                   (int)((Math.max(ba[2],bb[2])-gmin[2])/h) != ck) {
                  continue;
               }
               if (trianglesOverlap (a, b)) {
                  addOpp (lists, listIdx, a, b);
               }
               if (trianglesOverlap (b, a)) {
                  addOpp (lists, listIdx, b, a);
               }
            }
         }
      }
      for (int ti=0; ti<ntris; ti++) {
         if (listIdx[ti] != -1) {
            ArrayList<Integer> list = lists.get (listIdx[ti]);
            opp[ti] = new int[list.size()];
            for (int k=0; k<list.size(); k++) {
               opp[ti][k] = list.get(k);
            }
         }
      }
      return opp;
   }

   private void addOpp (
      ArrayList<ArrayList<Integer>> lists, int[] listIdx, int a, int b) {
      if (listIdx[a] == -1) {
         listIdx[a] = lists.size();
         lists.add (new ArrayList<>());
      }
      lists.get (listIdx[a]).add (b);
   }

   private boolean onPlane (int[] tri, Vector3d nrm, Point3d p0) {
      Vector3d d = new Vector3d();
      for (int vi : tri) {
         d.sub (myPos[vi], p0);
         if (Math.abs (nrm.dot (d)) > myTol) {
            return false;
         }
      }
      return true;
   }

   /**
    * Checks whether two coplanar triangles overlap with nonzero area, by
    * projecting onto the plane of ti and using a separating axis test with
    * a tolerance.
    */
   private Frame2d myOverlapFrame = new Frame2d();
   private double[][] myOverlapPt = new double[3][2];
   private double[][] myOverlapPs = new double[3][2];

   private boolean trianglesOverlap (int ti, int si) {
      Frame2d frame = myOverlapFrame;
      frame.set (myNrms.get(ti));
      double[][] pt = myOverlapPt;
      double[][] ps = myOverlapPs;
      int[] tt = myTris.get(ti);
      int[] ts = myTris.get(si);
      for (int k=0; k<3; k++) {
         frame.project (pt[k], myPos[tt[k]]);
         frame.project (ps[k], myPos[ts[k]]);
      }
      return !separated (pt, ps) && !separated (ps, pt);
   }

   private boolean separated (double[][] pa, double[][] pb) {
      for (int k=0; k<3; k++) {
         double[] a0 = pa[k];
         double[] a1 = pa[(k+1)%3];
         double ex = a1[0]-a0[0];
         double ey = a1[1]-a0[1];
         double len = Math.sqrt (ex*ex+ey*ey);
         if (len == 0) {
            continue;
         }
         // outward normal for CCW or CW; use sign relative to third vertex
         double nx = ey/len, ny = -ex/len;
         double[] a2 = pa[(k+2)%3];
         double s2 = nx*(a2[0]-a0[0]) + ny*(a2[1]-a0[1]);
         if (s2 > 0) {
            nx = -nx; ny = -ny;
         }
         // all of pb must be outside by more than tol
         boolean allOut = true;
         for (int j=0; j<3; j++) {
            double s = nx*(pb[j][0]-a0[0]) + ny*(pb[j][1]-a0[1]);
            if (s < myTol) {
               allOut = false;
               break;
            }
         }
         if (allOut) {
            return true;
         }
      }
      return false;
   }

   private static class Frame2d {
      Vector3d u = new Vector3d();
      Vector3d w = new Vector3d();

      Frame2d() {
      }

      Frame2d (Vector3d nrm) {
         set (nrm);
      }

      void set (Vector3d nrm) {
         u.perpendicular (nrm);
         u.normalize();
         w.cross (nrm, u);
      }

      void project (double[] res, Point3d p) {
         res[0] = u.dot(p);
         res[1] = w.dot(p);
      }

      double[] project (Point3d p) {
         return new double[] { u.dot(p), w.dot(p) };
      }
   }

   /* ---- cluster processing ---- */

   /**
    * A directed boundary edge of a cluster, together with the outside
    * triangle that contains the opposite edge.
    */
   private class BEdge {
      int a, b;
      int outside;
      boolean cancelled;

      BEdge (int a, int b, int outside) {
         this.a = a;
         this.b = b;
         this.outside = outside;
      }
   }

   private ArrayList<BEdge> findBoundaryEdges (
      ArrayList<Integer> tris, HashSet<Integer> inCluster) {
      // net multiplicity of each directed edge within the cluster
      HashMap<Long,Integer> net = new HashMap<>();
      for (int ti : tris) {
         int[] tri = myTris.get(ti);
         for (int k=0; k<3; k++) {
            int a = tri[k];
            int b = tri[(k+1)%3];
            net.merge (dkey (a, b), 1, Integer::sum);
            net.merge (dkey (b, a), -1, Integer::sum);
         }
      }
      ArrayList<BEdge> bedges = new ArrayList<>();
      for (long key : net.keySet()) {
         int m = net.get (key);
         if (m <= 0) {
            continue;
         }
         int a = keyTail (key);
         int b = keyHead (key);
         ArrayList<Integer> outs = new ArrayList<>();
         for (int oi : edgeList (b, a)) {
            if (!inCluster.contains (oi)) {
               outs.add (oi);
            }
         }
         if (m != 1 || outs.size() != 1) {
            return null; // open or ambiguous
         }
         bedges.add (new BEdge (a, b, outs.get(0)));
      }
      return bedges;
   }

   /**
    * Welds boundary vertices of a cluster that are within tolerance of
    * each other and not joined by an edge, by replacing each with a
    * representative in all triangles. Returns the set of representatives
    * involved, or null if the welding failed.
    */
   private HashSet<Integer> weldBoundaryVertices (ArrayList<BEdge> bedges) {
      ArrayList<Integer> verts = new ArrayList<>();
      HashSet<Integer> seen = new HashSet<>();
      for (BEdge be : bedges) {
         if (seen.add (be.a)) verts.add (be.a);
         if (seen.add (be.b)) verts.add (be.b);
      }
      HashMap<Integer,Integer> rep = new HashMap<>();
      for (int i=0; i<verts.size(); i++) {
         int u = verts.get(i);
         if (rep.containsKey (u)) {
            continue;
         }
         for (int j=i+1; j<verts.size(); j++) {
            int v = verts.get(j);
            if (rep.containsKey (v)) {
               continue;
            }
            if (myPos[u].distance (myPos[v]) < myTol &&
                !hasEdge (u, v) && !hasEdge (v, u)) {
               rep.put (v, u);
            }
         }
      }
      HashSet<Integer> reps = new HashSet<>();
      if (rep.isEmpty()) {
         return reps;
      }
      for (int ti=0; ti<myTris.size(); ti++) {
         int[] tri = myTris.get(ti);
         if (tri == null) {
            continue;
         }
         boolean change = false;
         int[] ntri = tri.clone();
         for (int k=0; k<3; k++) {
            Integer r = rep.get (tri[k]);
            if (r != null) {
               ntri[k] = r;
               change = true;
            }
         }
         if (change && !relabelTri (ti, ntri)) {
            if (debug) {
               System.out.println (
                  "  relabel failed: "+Arrays.toString(tri)+" -> "+
                  Arrays.toString(ntri)+" cluster="+myCluster[ti]);
            }
            return null;
         }
      }
      reps.addAll (rep.values());
      myNumWelds += rep.size();
      return reps;
   }

   private boolean processCluster (
      int cid, ArrayList<Integer> tris, Vector3d ref) {
      double dmin = Double.POSITIVE_INFINITY, dmax = -dmin;
      for (int ti : tris) {
         for (int vi : myTris.get(ti)) {
            double d = ref.dot (myPos[vi]);
            dmin = Math.min (dmin, d);
            dmax = Math.max (dmax, d);
         }
      }
      double spread = dmax-dmin;
      if (spread > 4*myTol) {
         if (debug) System.out.println (
            "cluster "+cid+": not planar, spread="+spread);
         return false;
      }
      beginTransaction();
      double v0 = 0;
      double clusterArea = 0;
      for (int ti : tris) {
         v0 += tetVolume (myTris.get(ti));
         clusterArea += area (myTris.get(ti));
      }
      ArrayList<int[]> newTris = new ArrayList<>();
      HashSet<Integer> checkVerts = new HashSet<>();
      if (!doProcessCluster (cid, tris, ref, newTris, checkVerts)) {
         rollback();
         return false;
      }
      double v1 = 0;
      for (int[] tri : newTris) {
         v1 += tetVolume (tri);
      }
      if (debug) {
         System.out.println (
            "cluster "+cid+": tris="+tris.size()+" new="+newTris.size()+
            " dvol="+(v1-v0)+" planeSpread="+spread);
      }
      // Volume check. Tet volumes are relative to the origin, but the
      // change is invariant since the cluster replacement preserves the
      // boundary chain.
      if (Math.abs (v1-v0) > 2*myTol*clusterArea + 1e-14) {
         if (debug) System.out.println ("  volume check failed");
         rollback();
         return false;
      }
      // (in global weld mode, validity is checked for the whole mesh after
      // all clusters have been processed)
      for (int vi : myAllowDupEdges ? new HashSet<Integer>() : checkVerts) {
         if (!isManifoldVertex (vi)) {
            if (debug) System.out.println ("  nonmanifold vertex "+vi);
            rollback();
            return false;
         }
      }
      endTransaction();
      return true;
   }

   private boolean doProcessCluster (
      int cid, ArrayList<Integer> tris, Vector3d ref,
      ArrayList<int[]> newTris, HashSet<Integer> checkVerts) {

      HashSet<Integer> inCluster = new HashSet<>(tris);
      Frame2d frame = new Frame2d (ref);
      ArrayList<BEdge> bedges = findBoundaryEdges (tris, inCluster);
      if (bedges == null) {
         return false;
      }
      HashSet<Integer> reps = weldBoundaryVertices (bedges);
      if (reps == null) {
         if (debug) System.out.println ("  weld failed");
         return false;
      }
      if (reps.size() > 0) {
         bedges = findBoundaryEdges (tris, inCluster);
         if (bedges == null) {
            return false;
         }
      }
      HashMap<Integer,double[]> xy = new HashMap<>();
      for (BEdge be : bedges) {
         xy.put (be.a, frame.project (myPos[be.a]));
         xy.put (be.b, frame.project (myPos[be.b]));
      }
      // split boundary edges at boundary vertices lying on them
      bedges = splitBoundaryEdges (bedges, xy, tris, inCluster, cid);
      if (bedges == null) {
         return false;
      }
      // cancel opposite pairs
      HashMap<Long,BEdge> emap = new HashMap<>();
      for (BEdge be : bedges) {
         emap.put (dkey (be.a, be.b), be);
      }
      int ncancel = 0;
      for (BEdge be : bedges) {
         if (be.cancelled) {
            continue;
         }
         BEdge opp = emap.get (dkey (be.b, be.a));
         if (opp != null && !opp.cancelled && opp.outside != be.outside) {
            be.cancelled = true;
            opp.cancelled = true;
            ncancel++;
         }
      }
      ArrayList<BEdge> remaining = new ArrayList<>();
      for (BEdge be : bedges) {
         checkVerts.add (be.a);
         checkVerts.add (be.b);
         if (!be.cancelled) {
            remaining.add (be);
         }
      }
      if (debug) {
         System.out.println (
            "  bedges="+bedges.size()+" welds="+reps.size()+
            " cancelled pairs="+ncancel+" remaining="+remaining.size());
      }
      // form loops and triangulate
      if (remaining.size() > 0) {
         ArrayList<int[]> loops = formLoops (remaining, xy);
         if (loops == null) {
            if (debug) {
               System.out.println ("  formLoops failed");
               HashMap<Integer,Integer> deg = new HashMap<>();
               for (BEdge be : remaining) {
                  deg.merge (be.a, 1, Integer::sum);
                  deg.merge (be.b, -1, Integer::sum);
               }
               for (int v : deg.keySet()) {
                  if (deg.get(v) != 0) {
                     System.out.println ("   vertex "+v+" out-in="+deg.get(v));
                  }
               }
               for (BEdge be : remaining) {
                  System.out.println ("   edge "+be.a+"->"+be.b+
                                      " out="+be.outside);
               }
            }
            return false;
         }
         if (!triangulateLoops (
                loops, xy, newTris, inCluster, tris, frame)) {
            if (debug) System.out.println ("  triangulateLoops failed");
            return false;
         }
      }
      HashSet<Long> newEdges = new HashSet<>();
      for (int[] tri : newTris) {
         for (int k=0; k<3; k++) {
            long dk = dkey (tri[k], tri[(k+1)%3]);
            if (!newEdges.add (dk)) {
               if (debug) System.out.println ("  duplicate new edge");
               return false;
            }
            ArrayList<Integer> list = myDirEdges.get (dk);
            if (list != null && !myAllowDupEdges) {
               for (int ti : list) {
                  if (!inCluster.contains (ti)) {
                     if (debug) System.out.println ("  new edge exists");
                     return false;
                  }
               }
            }
         }
      }
      for (int ti : tris) {
         removeTri (ti);
      }
      for (int[] tri : newTris) {
         addTri (tri, cid);
      }
      return true;
   }

   /**
    * Returns true if the triangles around a vertex form a single closed
    * fan.
    */
   private boolean isManifoldVertex (int vi) {
      HashMap<Integer,Integer> next = new HashMap<>();
      int ntris = 0;
      for (int[] tri : myTris) {
         if (tri == null) {
            continue;
         }
         for (int k=0; k<3; k++) {
            if (tri[k] == vi) {
               if (next.put (tri[(k+1)%3], tri[(k+2)%3]) != null) {
                  return false;
               }
               ntris++;
            }
         }
      }
      if (ntris == 0) {
         return true;
      }
      int start = next.keySet().iterator().next();
      int x = start;
      int cnt = 0;
      do {
         Integer y = next.get (x);
         if (y == null) {
            return false;
         }
         x = y;
         cnt++;
      }
      while (x != start && cnt <= ntris);
      return cnt == ntris;
   }

   /**
    * Splits boundary edges at boundary vertices lying on them (within
    * tolerance), splitting the corresponding outside triangles as well.
    * Returns the new list of boundary edges, or null if a split could not
    * be performed.
    */
   private ArrayList<BEdge> splitBoundaryEdges (
      ArrayList<BEdge> bedges, HashMap<Integer,double[]> xy,
      ArrayList<Integer> tris, HashSet<Integer> inCluster, int cid) {

      ArrayList<BEdge> result = new ArrayList<>();
      for (BEdge be : bedges) {
         double[] pa = xy.get (be.a);
         double[] pb = xy.get (be.b);
         double ex = pb[0]-pa[0];
         double ey = pb[1]-pa[1];
         double len2 = ex*ex + ey*ey;
         double len = Math.sqrt (len2);
         ArrayList<Integer> splits = new ArrayList<>();
         ArrayList<Double> params = new ArrayList<>();
         if (len > 2*myTol) {
            for (int v : xy.keySet()) {
               if (v == be.a || v == be.b) {
                  continue;
               }
               double[] pv = xy.get (v);
               double s = ((pv[0]-pa[0])*ex + (pv[1]-pa[1])*ey)/len2;
               if (s*len <= myTol || (1-s)*len <= myTol) {
                  continue;
               }
               double d = Math.abs ((pv[0]-pa[0])*ey - (pv[1]-pa[1])*ex)/len;
               if (d < myTol) {
                  // check 3D distance as well
                  if (distanceToSegment (v, be.a, be.b) < myTol) {
                     splits.add (v);
                     params.add (s);
                  }
               }
            }
         }
         if (splits.isEmpty()) {
            result.add (be);
            continue;
         }
         // sort splits by parameter
         Integer[] order = new Integer[splits.size()];
         for (int i=0; i<order.length; i++) {
            order[i] = i;
         }
         Arrays.sort (order, (i0, i1) ->
            Double.compare (params.get(i0), params.get(i1)));
         int[] chain = new int[order.length+2];
         chain[0] = be.a;
         for (int i=0; i<order.length; i++) {
            chain[i+1] = splits.get(order[i]);
         }
         chain[chain.length-1] = be.b;
         // split outside triangle (b, a, x) into a fan from x
         Integer oiObj = edgeTri (be.b, be.a, inCluster, false);
         if (oiObj == null) {
            return null;
         }
         int oi = oiObj;
         int[] otri = myTris.get(oi);
         int x = -1;
         for (int k=0; k<3; k++) {
            if (otri[k] == be.b && otri[(k+1)%3] == be.a) {
               x = otri[(k+2)%3];
            }
         }
         // inner triangle (a, b, y)
         Integer ii = edgeTri (be.a, be.b, inCluster, true);
         int y = -1;
         if (ii != null) {
            int[] itri = myTris.get(ii);
            for (int k=0; k<3; k++) {
               if (itri[k] == be.a && itri[(k+1)%3] == be.b) {
                  y = itri[(k+2)%3];
               }
            }
         }
         if (x == -1 || y == -1 || x == y) {
            result.add (be); // can't split; leave edge as is
            continue;
         }
         // check that the new edges do not exist already
         // (The chain edges themselves may already exist, typically as
         // opposite boundary edges that will then be cancelled; any
         // duplicates that remain are caught by the validity checks.)
         boolean ok = true;
         for (int i=1; i<chain.length-1 && ok; i++) {
            if (hasEdge (chain[i], x) || hasEdge (x, chain[i]) ||
                hasEdge (chain[i], y) || hasEdge (y, chain[i])) {
               ok = false;
            }
         }
         if (!ok) {
            result.add (be);
            continue;
         }
         int ocid = myCluster[oi];
         removeTri (oi);
         removeTri (ii);
         tris.remove (ii);
         inCluster.remove (ii);
         // new outside triangles (chain[i+1], chain[i], x) and inner
         // triangles (chain[i], chain[i+1], y)
         for (int i=0; i<chain.length-1; i++) {
            int nti = addTri (new int[] { chain[i+1], chain[i], x }, ocid);
            int nii = addTri (new int[] { chain[i], chain[i+1], y }, cid);
            tris.add (nii);
            inCluster.add (nii);
            result.add (new BEdge (chain[i], chain[i+1], nti));
         }
         myNumSplits++;
      }
      // refresh outside triangles, which may have been split
      for (BEdge be : result) {
         Integer oi = edgeTri (be.b, be.a, inCluster, false);
         if (oi == null) {
            return null;
         }
         be.outside = oi;
      }
      return result;
   }

   private double distanceToSegment (int p, int a, int b) {
      return LineSegment.distance (myPos[a], myPos[b], myPos[p]);
   }

   /**
    * Forms loops from directed boundary edges. Where a vertex has several
    * outgoing edges, the one turning most sharply to the right (clockwise
    * from the reverse of the incoming edge) is taken, so that each loop
    * bounds a region on its left.
    */
   private ArrayList<int[]> formLoops (
      ArrayList<BEdge> edges, HashMap<Integer,double[]> xy) {

      HashMap<Integer,ArrayList<BEdge>> out = new HashMap<>();
      for (BEdge be : edges) {
         ArrayList<BEdge> list = out.get (be.a);
         if (list == null) {
            list = new ArrayList<>();
            out.put (be.a, list);
         }
         list.add (be);
      }
      HashSet<BEdge> used = new HashSet<>();
      ArrayList<int[]> loops = new ArrayList<>();
      for (BEdge e0 : edges) {
         if (used.contains (e0)) {
            continue;
         }
         ArrayList<Integer> loop = new ArrayList<>();
         BEdge e = e0;
         int cnt = 0;
         while (e != null && !used.contains (e) && cnt++ <= edges.size()) {
            used.add (e);
            loop.add (e.a);
            ArrayList<BEdge> cands = out.get (e.b);
            BEdge next = null;
            if (cands != null) {
               double best = Double.POSITIVE_INFINITY;
               double[] pa = xy.get (e.a);
               double[] pb = xy.get (e.b);
               double rx = pa[0]-pb[0], ry = pa[1]-pb[1];
               double rang = Math.atan2 (ry, rx);
               for (BEdge c : cands) {
                  if (used.contains (c) && c != e0) {
                     continue;
                  }
                  double[] pc = xy.get (c.b);
                  double ang = Math.atan2 (pc[1]-pb[1], pc[0]-pb[0]);
                  // clockwise angle from reverse incoming direction
                  double cw = rang - ang;
                  while (cw <= 0) cw += 2*Math.PI;
                  while (cw > 2*Math.PI) cw -= 2*Math.PI;
                  if (cw < best) {
                     best = cw;
                     next = c;
                  }
               }
            }
            if (next == e0) {
               break;
            }
            e = next;
         }
         if (e == null || loop.size() < 2) {
            return null; // boundary does not close up
         }
         int[] arr = new int[loop.size()];
         for (int i=0; i<arr.length; i++) {
            arr[i] = loop.get(i);
         }
         loops.add (arr);
      }
      return loops;
   }

   private double signedArea (int[] loop, HashMap<Integer,double[]> xy) {
      double a = 0;
      for (int i=0; i<loop.length; i++) {
         double[] p0 = xy.get (loop[i]);
         double[] p1 = xy.get (loop[(i+1)%loop.length]);
         a += p0[0]*p1[1] - p1[0]*p0[1];
      }
      return a/2;
   }

   private boolean pointInLoop (
      double px, double py, int[] loop, HashMap<Integer,double[]> xy) {
      boolean inside = false;
      int n = loop.length;
      for (int i=0, j=n-1; i<n; j=i++) {
         double[] pi = xy.get (loop[i]);
         double[] pj = xy.get (loop[j]);
         if ((pi[1] > py) != (pj[1] > py)) {
            double xc = pj[0] + (py-pj[1])*(pi[0]-pj[0])/(pi[1]-pj[1]);
            if (px < xc) {
               inside = !inside;
            }
         }
      }
      return inside;
   }

   /**
    * Computes the winding number of a point with respect to the original
    * cluster triangles, as the sum of the orientations of the triangles
    * that strictly contain it. Returns Integer.MIN_VALUE if the point is
    * too close to a triangle edge for the result to be reliable.
    */
   private int coverage (
      double px, double py, ArrayList<double[][]> ctris, double eps) {
      int w = 0;
      for (double[][] t : ctris) {
         double o0 = orient (t[0], t[1], new double[] {px, py});
         double o1 = orient (t[1], t[2], new double[] {px, py});
         double o2 = orient (t[2], t[0], new double[] {px, py});
         double area = orient (t[0], t[1], t[2]);
         if (area == 0) {
            continue;
         }
         // normalize by edge lengths to get distances
         double l0 = Math.hypot (t[1][0]-t[0][0], t[1][1]-t[0][1]);
         double l1 = Math.hypot (t[2][0]-t[1][0], t[2][1]-t[1][1]);
         double l2 = Math.hypot (t[0][0]-t[2][0], t[0][1]-t[2][1]);
         double d0 = o0/l0, d1 = o1/l1, d2 = o2/l2;
         if (area > 0) {
            if (d0 > eps && d1 > eps && d2 > eps) {
               w++;
            }
            else if (d0 > -eps && d1 > -eps && d2 > -eps) {
               return Integer.MIN_VALUE;
            }
         }
         else {
            if (d0 < -eps && d1 < -eps && d2 < -eps) {
               w--;
            }
            else if (d0 < eps && d1 < eps && d2 < eps) {
               return Integer.MIN_VALUE;
            }
         }
      }
      return w;
   }

   /**
    * Estimates the winding number of the region to the left of a loop,
    * using test points just to the left of the loop's longer edges, and
    * taking the most common reliable value. Returns Integer.MIN_VALUE if
    * no reliable value is found.
    */
   private int leftWinding (
      int[] loop, HashMap<Integer,double[]> xy, ArrayList<double[][]> ctris) {
      int n = loop.length;
      Integer[] order = new Integer[n];
      double[] lens = new double[n];
      for (int k=0; k<n; k++) {
         double[] p0 = xy.get (loop[k]);
         double[] p1 = xy.get (loop[(k+1)%n]);
         lens[k] = Math.hypot (p1[0]-p0[0], p1[1]-p0[1]);
         order[k] = k;
      }
      Arrays.sort (order, (k0, k1) -> Double.compare (lens[k1], lens[k0]));
      HashMap<Integer,Integer> votes = new HashMap<>();
      int ntests = Math.min (n, 6);
      for (int i=0; i<ntests; i++) {
         int k = order[i];
         double len = lens[k];
         if (len <= 4*myTol) {
            continue;
         }
         double[] p0 = xy.get (loop[k]);
         double[] p1 = xy.get (loop[(k+1)%n]);
         double nx = -(p1[1]-p0[1])/len;
         double ny = (p1[0]-p0[0])/len;
         // For each test location, use the smallest offset giving a
         // reliable value, since the region to the left may be very thin.
         for (double frac : new double[] { 0.5, 0.3, 0.7 }) {
            for (double off : new double[] { 1e-7*len, 1e-5*len, 1e-3*len }) {
               double px = p0[0] + frac*(p1[0]-p0[0]) + off*nx;
               double py = p0[1] + frac*(p1[1]-p0[1]) + off*ny;
               int w = coverage (px, py, ctris, 0.1*off);
               if (w != Integer.MIN_VALUE) {
                  votes.merge (w, 1, Integer::sum);
                  break;
               }
            }
         }
      }
      if (debug) {
         System.out.println ("    winding votes "+votes);
      }
      int best = Integer.MIN_VALUE;
      int bestCnt = 0;
      for (int w : votes.keySet()) {
         if (votes.get(w) > bestCnt) {
            bestCnt = votes.get(w);
            best = w;
         }
      }
      return best;
   }

   /**
    * Determines the winding number of the region to the left of each loop,
    * using the original cluster triangles, and triangulates the regions
    * with winding number +1 or -1. Loops with (nearly) zero area are
    * triangulated individually.
    */
   private boolean triangulateLoops (
      ArrayList<int[]> loops, HashMap<Integer,double[]> xy,
      ArrayList<int[]> newTris, HashSet<Integer> inCluster,
      ArrayList<Integer> clusterTris, Frame2d frame) {

      int nl = loops.size();
      ArrayList<double[][]> ctris = new ArrayList<>();
      for (int ti : clusterTris) {
         int[] tri = myTris.get(ti);
         if (tri != null) {
            ctris.add (new double[][] {
                  frame.project (myPos[tri[0]]),
                  frame.project (myPos[tri[1]]),
                  frame.project (myPos[tri[2]]) });
         }
      }
      double[] areas = new double[nl];
      boolean[] zeroArea = new boolean[nl];
      int[] winding = new int[nl];
      for (int i=0; i<nl; i++) {
         int[] loop = loops.get(i);
         areas[i] = signedArea (loop, xy);
         double perim = 0;
         for (int k=0; k<loop.length; k++) {
            double[] p0 = xy.get (loop[k]);
            double[] p1 = xy.get (loop[(k+1)%loop.length]);
            perim += Math.hypot (p1[0]-p0[0], p1[1]-p0[1]);
         }
         zeroArea[i] = Math.abs(areas[i]) <= myTol*perim;
         if (!zeroArea[i]) {
            // Each boundary edge has winding(left) - winding(right) = 1. The
            // loop is used by the +1 region on its left if its left winding
            // is 1, or by the -1 region on its right if its left winding
            // is 0. We store the winding of the region using the loop.
            int wl = leftWinding (loop, xy, ctris);
            if (wl == 1) {
               winding[i] = 1;
            }
            else if (wl == 0) {
               winding[i] = -1;
            }
            else {
               // can't classify; triangulate individually
               if (debug) {
                  System.out.println ("  bad left winding "+wl+
                                      " for loop "+i);
               }
               zeroArea[i] = true;
            }
         }
      }
      // A loop is the outer boundary of its region if it is CCW (for +1
      // regions) or CW (for -1 regions); otherwise it is a hole.
      boolean[] isOuter = new boolean[nl];
      for (int i=0; i<nl; i++) {
         isOuter[i] = !zeroArea[i] && ((areas[i] > 0) == (winding[i] > 0));
      }
      int[] parent = new int[nl];
      Arrays.fill (parent, -1);
      for (int i=0; i<nl; i++) {
         if (zeroArea[i] || isOuter[i]) {
            continue;
         }
         // hole: find smallest outer loop with same winding containing it
         double[] tp = xy.get (loops.get(i)[0]);
         double amin = Double.POSITIVE_INFINITY;
         int candidates = 0;
         int only = -1;
         for (int j=0; j<nl; j++) {
            if (j == i || !isOuter[j] || winding[j] != winding[i]) {
               continue;
            }
            candidates++;
            only = j;
            if (pointInLoop (tp[0], tp[1], loops.get(j), xy) &&
                Math.abs(areas[j]) < amin) {
               amin = Math.abs(areas[j]);
               parent[i] = j;
            }
         }
         if (parent[i] == -1 && candidates == 1) {
            parent[i] = only;
         }
         if (parent[i] == -1) {
            // Can't classify (e.g., a thin region whose boundary crosses
            // itself due to round-off). Triangulate the loop individually;
            // this preserves the total signed area, and hence the volume.
            if (debug) System.out.println ("  no outer for hole "+i);
            zeroArea[i] = true;
         }
      }
      if (debug) {
         for (int i=0; i<nl; i++) {
            System.out.println (
               "  loop "+i+" n="+loops.get(i).length+" area="+areas[i]+
               (zeroArea[i] ? " (zero)" : "")+
               " winding="+winding[i]+" parent="+parent[i]);
         }
      }
      HashSet<Long> edgeSet = new HashSet<>();
      for (long dk : myDirEdges.keySet()) {
         int a = keyTail (dk);
         int b = keyHead (dk);
         for (int ti : myDirEdges.get (dk)) {
            if (!inCluster.contains (ti)) {
               edgeSet.add (ukey (a, b));
            }
         }
      }
      for (int[] loop : loops) {
         for (int k=0; k<loop.length; k++) {
            edgeSet.add (ukey (loop[k], loop[(k+1)%loop.length]));
         }
      }
      for (int i=0; i<nl; i++) {
         if (zeroArea[i]) {
            // triangulate individually; orientation is immaterial
            earClip (loops.get(i), xy, newTris, edgeSet);
            continue;
         }
         if (!isOuter[i]) {
            continue; // hole, handled with its outer loop
         }
         int w = winding[i];
         ArrayList<int[]> holes = new ArrayList<>();
         for (int j=0; j<nl; j++) {
            if (parent[j] == i) {
               holes.add (loops.get(j));
            }
         }
         int[] poly = loops.get(i);
         if (w < 0) {
            // triangulate the reversed polygon, then reverse triangles
            poly = reversed (poly);
            ArrayList<int[]> rholes = new ArrayList<>();
            for (int[] h : holes) {
               rholes.add (reversed (h));
            }
            holes = rholes;
         }
         if (holes.size() > 0) {
            poly = bridgeHoles (poly, holes, xy, edgeSet);
         }
         int oldSize = newTris.size();
         earClip (poly, xy, newTris, edgeSet);
         if (w < 0) {
            for (int k=oldSize; k<newTris.size(); k++) {
               int[] tri = newTris.get(k);
               int tmp = tri[1]; tri[1] = tri[2]; tri[2] = tmp;
            }
         }
      }
      return true;
   }

   private boolean computeWinding (
      int i, int[] parent, double[] areas, int[] winding, boolean[] done,
      int depth) {
      if (done[i]) {
         return true;
      }
      if (depth > parent.length) {
         return false; // cycle
      }
      int base = 0;
      if (parent[i] != -1) {
         if (!computeWinding (
                parent[i], parent, areas, winding, done, depth+1)) {
            return false;
         }
         base = winding[parent[i]];
      }
      winding[i] = base + (areas[i] > 0 ? 1 : -1);
      done[i] = true;
      return true;
   }

   private double[] testPoint (int[] loop, HashMap<Integer,double[]> xy) {
      int kmax = 0;
      double lmax = -1;
      for (int k=0; k<loop.length; k++) {
         double[] p0 = xy.get (loop[k]);
         double[] p1 = xy.get (loop[(k+1)%loop.length]);
         double l = Math.hypot (p1[0]-p0[0], p1[1]-p0[1]);
         if (l > lmax) {
            lmax = l;
            kmax = k;
         }
      }
      double[] p0 = xy.get (loop[kmax]);
      double[] p1 = xy.get (loop[(kmax+1)%loop.length]);
      double mx = (p0[0]+p1[0])/2;
      double my = (p0[1]+p1[1])/2;
      if (lmax == 0) {
         return new double[] { mx, my };
      }
      // point slightly to the left; the region on the left belongs to
      // this loop, so a point there is inside any loop that contains it
      double eps = 1e-6*lmax;
      double nx = -(p1[1]-p0[1])/lmax;
      double ny = (p1[0]-p0[0])/lmax;
      return new double[] { mx + eps*nx, my + eps*ny };
   }

   private static int[] reversed (int[] ids) {
      int[] rev = new int[ids.length];
      for (int i=0; i<ids.length; i++) {
         rev[i] = ids[ids.length-1-i];
      }
      return rev;
   }

   private int[] bridgeHoles (
      int[] outer, ArrayList<int[]> holes, HashMap<Integer,double[]> xy,
      HashSet<Long> edgeSet) {

      ArrayList<Integer> poly = new ArrayList<>();
      for (int id : outer) {
         poly.add (id);
      }
      for (int[] hole : holes) {
         // closest (hole vertex, polygon vertex) pair whose bridge does not
         // cross existing polygon or hole edges
         int bestH = -1, bestP = -1;
         double bestD = Double.POSITIVE_INFINITY;
         for (int ih=0; ih<hole.length; ih++) {
            double[] ph = xy.get (hole[ih]);
            for (int ip=0; ip<poly.size(); ip++) {
               int id = poly.get(ip);
               if (id == hole[ih] ||
                   edgeSet.contains (ukey (id, hole[ih]))) {
                  continue;
               }
               double[] pp = xy.get (id);
               double d = Math.hypot (pp[0]-ph[0], pp[1]-ph[1]);
               if (d < bestD && !crosses (ph, pp, id, hole[ih], poly, holes,
                                          xy)) {
                  bestD = d;
                  bestH = ih;
                  bestP = ip;
               }
            }
         }
         if (bestH == -1) {
            bestH = 0;
            bestP = 0;
         }
         int ido = poly.get(bestP);
         ArrayList<Integer> insert = new ArrayList<>();
         for (int k=0; k<=hole.length; k++) {
            insert.add (hole[(bestH+k)%hole.length]);
         }
         insert.add (ido);
         poly.addAll (bestP+1, insert);
         edgeSet.add (ukey (ido, hole[bestH]));
      }
      int[] res = new int[poly.size()];
      for (int i=0; i<res.length; i++) {
         res[i] = poly.get(i);
      }
      return res;
   }

   private boolean crosses (
      double[] p0, double[] p1, int id0, int id1, ArrayList<Integer> poly,
      ArrayList<int[]> holes, HashMap<Integer,double[]> xy) {
      int n = poly.size();
      for (int k=0; k<n; k++) {
         if (segCross (p0, p1, id0, id1, poly.get(k), poly.get((k+1)%n), xy)) {
            return true;
         }
      }
      for (int[] h : holes) {
         for (int k=0; k<h.length; k++) {
            if (segCross (p0, p1, id0, id1, h[k], h[(k+1)%h.length], xy)) {
               return true;
            }
         }
      }
      return false;
   }

   private static double orient (double[] a, double[] b, double[] c) {
      return (b[0]-a[0])*(c[1]-a[1]) - (b[1]-a[1])*(c[0]-a[0]);
   }

   private boolean segCross (
      double[] a, double[] b, int ida, int idb, int i0, int i1,
      HashMap<Integer,double[]> xy) {
      if (i0 == ida || i0 == idb || i1 == ida || i1 == idb) {
         return false;
      }
      double[] c = xy.get (i0);
      double[] d = xy.get (i1);
      double o1 = orient (a, b, c), o2 = orient (a, b, d);
      double o3 = orient (c, d, a), o4 = orient (c, d, b);
      return ((o1 > 0 && o2 < 0) || (o1 < 0 && o2 > 0)) &&
             ((o3 > 0 && o4 < 0) || (o3 < 0 && o4 > 0));
   }

   /**
    * Ear clipping that always produces n-2 triangles, preferring valid
    * ears with the best shape and avoiding duplicate edges.
    */
   private void earClip (
      int[] poly, HashMap<Integer,double[]> xy, ArrayList<int[]> tris,
      HashSet<Long> edgeSet) {

      int n = poly.length;
      if (n < 3) {
         return;
      }
      int[] prev = new int[n];
      int[] next = new int[n];
      for (int k=0; k<n; k++) {
         prev[k] = (k-1+n)%n;
         next[k] = (k+1)%n;
      }
      int remaining = n;
      int start = 0;
      while (remaining > 3) {
         int bestValid = -1, bestNoDup = -1, bestAny = -1;
         double qValid = Double.NEGATIVE_INFINITY;
         double qNoDup = Double.NEGATIVE_INFINITY;
         double qAny = Double.NEGATIVE_INFINITY;
         int i = start;
         for (int cnt=0; cnt<remaining; cnt++, i=next[i]) {
            int ip = prev[i], in = next[i];
            int gp = poly[ip], gi = poly[i], gn = poly[in];
            if (gp == gi || gi == gn || gp == gn) {
               continue;
            }
            double[] pp = xy.get(gp), pi = xy.get(gi), pn = xy.get(gn);
            double area = orient (pp, pi, pn);
            double l2 = sq(pi[0]-pp[0]) + sq(pi[1]-pp[1]) +
               sq(pn[0]-pi[0]) + sq(pn[1]-pi[1]) +
               sq(pp[0]-pn[0]) + sq(pp[1]-pn[1]);
            double q = (l2 > 0 ? area/l2 : 0);
            if (q > qAny) {
               qAny = q;
               bestAny = i;
            }
            if (edgeSet.contains (ukey (gp, gn))) {
               continue;
            }
            if (q > qNoDup) {
               qNoDup = q;
               bestNoDup = i;
            }
            if (area > 0 && q > qValid &&
                earEmpty (ip, i, in, poly, xy, next, remaining)) {
               qValid = q;
               bestValid = i;
            }
         }
         int ear = bestValid != -1 ? bestValid :
            (bestNoDup != -1 ? bestNoDup : (bestAny != -1 ? bestAny : start));
         int ip = prev[ear], in = next[ear];
         tris.add (new int[] { poly[ip], poly[ear], poly[in] });
         edgeSet.add (ukey (poly[ip], poly[in]));
         next[ip] = in;
         prev[in] = ip;
         start = in;
         remaining--;
      }
      int i0 = start, i1 = next[i0], i2 = next[i1];
      tris.add (new int[] { poly[i0], poly[i1], poly[i2] });
   }

   private static double sq (double x) {
      return x*x;
   }

   private boolean earEmpty (
      int ip, int i, int in, int[] poly, HashMap<Integer,double[]> xy,
      int[] next, int remaining) {
      int gp = poly[ip], gi = poly[i], gn = poly[in];
      double[] a = xy.get(gp), b = xy.get(gi), c = xy.get(gn);
      int k = next[in];
      for (int cnt=0; cnt<remaining-3; cnt++, k=next[k]) {
         int gk = poly[k];
         if (gk == gp || gk == gi || gk == gn) {
            continue;
         }
         double[] p = xy.get(gk);
         if (orient (a, b, p) > 0 && orient (b, c, p) > 0 &&
             orient (c, a, p) > 0) {
            return false;
         }
      }
      return true;
   }
}
