/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.*;

import maspack.matrix.*;
import maspack.util.LongHashSet;

/**
 * Fills holes in a polygonal mesh with triangles. A hole is a loop of open
 * half-edges (those with no opposite). Each loop is filled using the
 * dynamic programming method of Liepa ("Filling Holes in Meshes",
 * Eurographics Symposium on Geometry Processing, 2003), which finds the
 * triangulation of the loop that minimizes the maximum dihedral angle
 * between adjacent triangles (including the faces adjoining the loop), and
 * then the total area. Since it works in 3D, it handles non-planar holes.
 * Diagonals that are already mesh edges are never used, so that filling
 * does not create non-manifold edges, and triangles whose altitude is
 * small compared with their longest edge are avoided where possible.
 *
 * <p>The method takes O(n^3) time and O(n^2) memory for a loop with n
 * edges. Loops with more than {@link #getMaxDPSize} edges, or for which no
 * valid triangulation is found, are instead filled by projecting them onto
 * their mean plane and triangulating them with a {@link
 * Polygon3dTriangulator}, if this fallback is enabled.
 *
 * <p>Loops that pass through a vertex more than once are split there into
 * separate loops. New faces are oriented consistently with the faces
 * adjoining each loop.
 */
public class MeshHoleFiller {

   private int myMaxHoleSize = 0;
   private int myMaxDPSize = 500;
   private double myMinAltitudeRatio = 1e-8;
   private boolean myPlanarFallback = true;

   private ArrayList<Face> myAddedFaces = new ArrayList<>();
   private int myNumFilled;
   private int myNumFailed;
   private int myNumFallbacks;

   /**
    * Creates a new hole filler with default settings.
    */
   public MeshHoleFiller() {
   }

   /**
    * Sets the maximum number of edges in holes that are filled by {@link
    * #fillHoles}. A value {@code <= 0} (the default) means that holes of
    * any size are filled.
    *
    * @param max maximum number of hole edges, or {@code <= 0} for no limit
    */
   public void setMaxHoleSize (int max) {
      myMaxHoleSize = max;
   }

   /**
    * Queries the maximum number of edges in holes that are filled. See
    * {@link #setMaxHoleSize}.
    *
    * @return maximum number of hole edges, or {@code <= 0} for no limit
    */
   public int getMaxHoleSize() {
      return myMaxHoleSize;
   }

   /**
    * Sets the maximum number of edges in loops that are filled by dynamic
    * programming. Larger loops are filled by the planar fallback, if it is
    * enabled, and are otherwise left open. The default is 500.
    *
    * @param max maximum number of loop edges for dynamic programming
    */
   public void setMaxDPSize (int max) {
      myMaxDPSize = max;
   }

   /**
    * Queries the maximum number of edges in loops that are filled by
    * dynamic programming. See {@link #setMaxDPSize}.
    *
    * @return maximum number of loop edges for dynamic programming
    */
   public int getMaxDPSize() {
      return myMaxDPSize;
   }

   /**
    * Sets the minimum ratio of a fill triangle's altitude to its longest
    * edge. Triangles below this ratio are avoided unless no triangulation
    * without them exists. The default is {@code 1e-8}.
    *
    * @param ratio minimum altitude ratio
    */
   public void setMinAltitudeRatio (double ratio) {
      myMinAltitudeRatio = ratio;
   }

   /**
    * Queries the minimum altitude ratio for fill triangles. See {@link
    * #setMinAltitudeRatio}.
    *
    * @return minimum altitude ratio
    */
   public double getMinAltitudeRatio() {
      return myMinAltitudeRatio;
   }

   /**
    * Sets whether loops that are too large for dynamic programming, or for
    * which it fails, are filled by planar triangulation. The default is
    * {@code true}.
    *
    * @param enable if {@code true}, enables the planar fallback
    */
   public void setPlanarFallback (boolean enable) {
      myPlanarFallback = enable;
   }

   /**
    * Queries whether the planar fallback is enabled. See {@link
    * #setPlanarFallback}.
    *
    * @return {@code true} if the planar fallback is enabled
    */
   public boolean getPlanarFallback() {
      return myPlanarFallback;
   }

   /**
    * Returns the faces added since the last call to {@link #fillHoles} or
    * {@link #clearResults}.
    *
    * @return added faces
    */
   public ArrayList<Face> getAddedFaces() {
      return myAddedFaces;
   }

   /**
    * Returns the number of loops filled since the last call to {@link
    * #fillHoles} or {@link #clearResults}.
    *
    * @return number of loops filled
    */
   public int numFilled() {
      return myNumFilled;
   }

   /**
    * Returns the number of loops that could not be filled since the last
    * call to {@link #fillHoles} or {@link #clearResults}.
    *
    * @return number of loops not filled
    */
   public int numFailed() {
      return myNumFailed;
   }

   /**
    * Returns the number of loops filled by the planar fallback since the
    * last call to {@link #fillHoles} or {@link #clearResults}.
    *
    * @return number of loops filled by the planar fallback
    */
   public int numFallbacks() {
      return myNumFallbacks;
   }

   /**
    * Clears the added faces and the counts of filled, failed and fallback
    * loops.
    */
   public void clearResults() {
      myAddedFaces.clear();
      myNumFilled = 0;
      myNumFailed = 0;
      myNumFallbacks = 0;
   }

   /**
    * Fills the holes of a mesh that have no more than {@link
    * #getMaxHoleSize} edges. Results are available from {@link
    * #getAddedFaces}, {@link #numFilled}, {@link #numFailed} and {@link
    * #numFallbacks}.
    *
    * @param mesh mesh whose holes are to be filled
    * @return number of holes filled
    */
   public int fillHoles (PolygonalMesh mesh) {
      clearResults();
      for (ArrayList<HalfEdge> loop : findBoundaryLoops (mesh)) {
         int n = loop.size();
         if (n < 3 || (myMaxHoleSize > 0 && n > myMaxHoleSize)) {
            continue;
         }
         fillLoop (mesh, loop, /*closed=*/true);
      }
      return myNumFilled;
   }

   /**
    * Fills a polygon bounded by a chain of open half-edges, ordered so that
    * the head of each is the tail of the next. If {@code closed} is {@code
    * true}, the chain must form a closed loop. Otherwise, the polygon is
    * closed by a chord from the head of the last half-edge to the tail of
    * the first, which is left open; this fails if the chord is already a
    * mesh edge. The added faces and the counts of filled, failed and
    * fallback loops are accumulated.
    *
    * @param mesh mesh containing the half-edges
    * @param edges chain of open half-edges
    * @param closed whether the chain forms a closed loop
    * @return {@code true} if the polygon was filled
    */
   public boolean fillLoop (
      PolygonalMesh mesh, List<HalfEdge> edges, boolean closed) {
      int ne = edges.size();
      int n = closed ? ne : ne+1;
      if (n < 3) {
         myNumFailed++;
         return false;
      }
      Vertex3d[] v = new Vertex3d[n];
      for (int i=0; i<ne; i++) {
         v[i] = edges.get(i).tail;
      }
      if (!closed) {
         v[n-1] = edges.get(ne-1).head;
      }
      ArrayList<int[]> tris = null;
      if (n <= myMaxDPSize) {
         // avoid slivers if possible
         tris = triangulateDP (edges, v, closed, myMinAltitudeRatio);
         if (tris == null && myMinAltitudeRatio > 0) {
            tris = triangulateDP (edges, v, closed, 0);
         }
      }
      if (tris == null && myPlanarFallback) {
         tris = triangulatePlanar (v, closed);
         if (tris != null) {
            myNumFallbacks++;
         }
      }
      if (tris == null) {
         myNumFailed++;
         return false;
      }
      for (int[] t : tris) {
         myAddedFaces.add (mesh.addFace (v[t[0]], v[t[1]], v[t[2]]));
      }
      myNumFilled++;
      return true;
   }

   /**
    * Returns true if vertices a and b are joined by a mesh edge.
    */
   private static boolean isMeshEdge (Vertex3d a, Vertex3d b) {
      return (a.findIncidentHalfEdge (b) != null ||
              b.findIncidentHalfEdge (a) != null);
   }

   /**
    * Triangulates the polygon with vertices v by dynamic programming,
    * returning triangles as index triples oriented opposite to the polygon
    * edges, or {@code null} if there is no valid triangulation.
    */
   private ArrayList<int[]> triangulateDP (
      List<HalfEdge> edges, Vertex3d[] v, boolean closed,
      double minAltRatio) {

      int n = v.length;
      int ne = edges.size();
      Point3d[] p = new Point3d[n];
      for (int i=0; i<n; i++) {
         p[i] = v[i].pnt;
      }
      // normals of the existing faces across polygon edge (i,i+1); null for
      // the chord
      Vector3d[] bnrm = new Vector3d[n];
      for (int i=0; i<ne; i++) {
         bnrm[i] = new Vector3d();
         edges.get(i).getFace().computeNormal (bnrm[i]);
      }
      // legal[i][k]: diagonal (i,k) is not already a mesh edge
      boolean[][] legal = new boolean[n][n];
      for (int i=0; i<n; i++) {
         for (int k=i+2; k<n; k++) {
            if (closed && i == 0 && k == n-1) {
               legal[i][k] = true;
            }
            else {
               legal[i][k] = (v[i] != v[k] && !isMeshEdge (v[i], v[k]));
            }
         }
      }
      double INF = Double.POSITIVE_INFINITY;
      // for the sub-polygon (i..k): maximum dihedral angle measure
      // (1-cos), total area, the apex m of the triangle on (i,k), and that
      // triangle's unit normal
      double[][] wang = new double[n][n];
      double[][] warea = new double[n][n];
      int[][] best = new int[n][n];
      double[][] tnx = new double[n][n];
      double[][] tny = new double[n][n];
      double[][] tnz = new double[n][n];
      for (int i=0; i<n-1; i++) {
         best[i][i+1] = -1;
      }
      Vector3d nt = new Vector3d();
      Vector3d e1 = new Vector3d();
      Vector3d e2 = new Vector3d();
      for (int len=2; len<n; len++) {
         for (int i=0; i+len<n; i++) {
            int k = i+len;
            wang[i][k] = INF;
            warea[i][k] = INF;
            best[i][k] = -2;
            if (!legal[i][k]) {
               continue;
            }
            for (int m=i+1; m<k; m++) {
               if (best[i][m] == -2 || best[m][k] == -2) {
                  continue;
               }
               // new triangle is (k, m, i), reversing the loop direction
               e1.sub (p[m], p[k]);
               e2.sub (p[i], p[k]);
               nt.cross (e1, e2);
               double area = 0.5*nt.norm();
               if (area == 0) {
                  continue;
               }
               if (minAltRatio > 0) {
                  double lmax2 = Math.max (
                     p[k].distanceSquared (p[m]),
                     Math.max (p[m].distanceSquared (p[i]),
                               p[i].distanceSquared (p[k])));
                  // altitude = 2 area/lmax
                  if (2*area <= minAltRatio*lmax2) {
                     continue;
                  }
               }
               nt.scale (0.5/area);
               double ang = Math.max (wang[i][m], wang[m][k]);
               if (m == i+1) {
                  ang = Math.max (ang, 1-nt.dot(bnrm[i]));
               }
               else {
                  ang = Math.max (
                     ang, 1-(nt.x*tnx[i][m]+nt.y*tny[i][m]+nt.z*tnz[i][m]));
               }
               if (k == m+1) {
                  ang = Math.max (ang, 1-nt.dot(bnrm[m]));
               }
               else {
                  ang = Math.max (
                     ang, 1-(nt.x*tnx[m][k]+nt.y*tny[m][k]+nt.z*tnz[m][k]));
               }
               if (i == 0 && k == n-1 && bnrm[n-1] != null) {
                  ang = Math.max (ang, 1-nt.dot(bnrm[n-1]));
               }
               double a = area + warea[i][m] + warea[m][k];
               if (ang < wang[i][k] - 1e-12 ||
                   (ang <= wang[i][k] + 1e-12 && a < warea[i][k])) {
                  wang[i][k] = ang;
                  warea[i][k] = a;
                  best[i][k] = m;
                  tnx[i][k] = nt.x;
                  tny[i][k] = nt.y;
                  tnz[i][k] = nt.z;
               }
            }
         }
      }
      if (best[0][n-1] < 0) {
         return null;
      }
      ArrayList<int[]> tris = new ArrayList<>();
      ArrayDeque<int[]> stack = new ArrayDeque<>();
      stack.push (new int[] {0, n-1});
      while (!stack.isEmpty()) {
         int[] ik = stack.pop();
         int m = best[ik[0]][ik[1]];
         if (m < 0) {
            continue;
         }
         tris.add (new int[] {ik[1], m, ik[0]});
         stack.push (new int[] {ik[0], m});
         stack.push (new int[] {m, ik[1]});
      }
      return tris;
   }

   /**
    * Triangulates the polygon with vertices v by projecting it onto its
    * mean plane, returning triangles as index triples oriented opposite to
    * the polygon edges, or {@code null} if the triangulation is not valid.
    */
   private ArrayList<int[]> triangulatePlanar (Vertex3d[] v, boolean closed) {
      int n = v.length;
      Point3d[] pos = new Point3d[n];
      int[] loop = new int[n];
      HashMap<Vertex3d,Integer> local = new HashMap<>();
      for (int i=0; i<n; i++) {
         pos[i] = v[i].pnt;
         loop[n-1-i] = i; // reversed, for the orientation of the fill
         local.put (v[i], i);
      }
      if (local.size() < n) {
         return null; // repeated vertex
      }
      // existing mesh edges between loop vertices must not be used as
      // diagonals
      LongHashSet edges = new LongHashSet();
      for (int i=0; i<n; i++) {
         Iterator<HalfEdge> it = v[i].getIncidentHalfEdges();
         while (it.hasNext()) {
            Integer j = local.get (it.next().tail);
            if (j != null) {
               edges.add (Polygon3dTriangulator.edgeKey (i, j));
            }
         }
      }
      if (!closed && edges.contains (
             Polygon3dTriangulator.edgeKey (0, n-1))) {
         return null; // chord is already a mesh edge
      }
      Polygon3dTriangulator triangulator = new Polygon3dTriangulator();
      triangulator.setEdgeSet (edges);
      ArrayList<int[]> tris = new ArrayList<>();
      if (!triangulator.triangulate (tris, pos, loop, null, (Vector3d)null)) {
         return null;
      }
      return tris;
   }

   /**
    * Finds the boundary loops of a mesh. Each loop is a list of open
    * half-edges (those with no opposite), ordered so that the head of each
    * is the tail of the next. Loops that pass through a vertex more than
    * once are split there.
    *
    * @param mesh mesh to search
    * @return list of boundary loops
    */
   public static ArrayList<ArrayList<HalfEdge>> findBoundaryLoops (
      PolygonalMesh mesh) {
      // open half-edges, keyed by tail vertex
      LinkedHashMap<Vertex3d,ArrayList<HalfEdge>> outgoing =
         new LinkedHashMap<>();
      for (Face f : mesh.getFaces()) {
         HalfEdge he = f.firstHalfEdge();
         do {
            if (he.opposite == null) {
               outgoing.computeIfAbsent (
                  he.tail, k -> new ArrayList<>()).add (he);
            }
            he = he.getNext();
         } while (he != f.firstHalfEdge());
      }
      ArrayList<ArrayList<HalfEdge>> loops = new ArrayList<>();
      HashSet<HalfEdge> used = new HashSet<>();
      for (ArrayList<HalfEdge> list : new ArrayList<>(outgoing.values())) {
         for (HalfEdge hs : list) {
            if (used.contains (hs)) {
               continue;
            }
            ArrayList<HalfEdge> path = new ArrayList<>();
            HashMap<Vertex3d,Integer> pos = new HashMap<>();
            HalfEdge he = hs;
            while (he != null && !used.contains (he)) {
               used.add (he);
               Integer k = pos.get (he.tail);
               if (k != null) {
                  // pinch: split off the sub-loop starting at k
                  ArrayList<HalfEdge> sub =
                     new ArrayList<>(path.subList (k, path.size()));
                  for (HalfEdge h : sub) {
                     pos.remove (h.tail);
                  }
                  path.subList (k, path.size()).clear();
                  loops.add (sub);
               }
               pos.put (he.tail, path.size());
               path.add (he);
               HalfEdge next = null;
               ArrayList<HalfEdge> outs = outgoing.get (he.head);
               if (outs != null) {
                  for (HalfEdge h : outs) {
                     if (!used.contains (h)) {
                        next = h;
                        break;
                     }
                  }
               }
               he = next;
            }
            if (path.size() > 0 &&
                path.get(0).tail == path.get(path.size()-1).head) {
               loops.add (path);
            }
            else if (path.size() > 0) {
               // open chain (as for a non-manifold boundary): keep only a
               // closed tail
               Integer k = pos.get (path.get(path.size()-1).head);
               if (k != null) {
                  loops.add (new ArrayList<>(path.subList (k, path.size())));
               }
            }
         }
      }
      return loops;
   }
}
