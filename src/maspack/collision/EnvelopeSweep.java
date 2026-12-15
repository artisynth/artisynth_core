/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;

import maspack.geometry.Face;
import maspack.geometry.PolygonalMesh;
import maspack.geometry.RobustPreds;
import maspack.geometry.Vertex3d;
import maspack.matrix.Point2d;
import maspack.matrix.Point3d;
import maspack.matrix.RotationMatrix3d;
import maspack.matrix.Vector3d;

/**
 * Builds the solid swept out by a closed triangular mesh B as it moves along
 * a direction u, truncated at a plane below B, as a single 2.5D solid.
 *
 * <p>The computation takes place in a frame F whose z axis is parallel to
 * u. In F, the swept solid is the set of points (x, y, z) with zlow &lt;= z
 * &lt;= h(x,y), where h(x,y) is the largest z of B above (x,y). h is attained
 * on the <i>front</i> faces of B: those whose projections onto the xy plane
 * are counterclockwise. h is continuous except along the projections of
 * <i>silhouette</i> edges, which are the edges between a front face and a
 * face that is not front facing.
 *
 * <p>All combinatorial decisions are made with exact predicates, applied to
 * projected coordinates that are computed once. Face classes and silhouette
 * edges are therefore consistent with each other, for any u.
 *
 * <p>Optionally, front faces that are nearly vertical can be reclassified
 * as vertical (see the {@code minFrontCos} constructor arguments). This only
 * ever removes faces from the front set, which is safe: the boundary of any
 * set of faces on a closed mesh is a set of closed curves, and the
 * remaining front faces still have counterclockwise projections. The
 * reverse, promoting a face that is not counterclockwise, is not safe.
 */
public class EnvelopeSweep {

   /**
    * Face class: the projection of the face is counterclockwise.
    */
   public static final int FRONT = 1;

   /**
    * Face class: the projection of the face is exactly degenerate.
    */
   public static final int VERTICAL = 0;

   /**
    * Face class: the projection of the face is clockwise.
    */
   public static final int BACK = -1;

   // vertex coordinates in frame F, and their xy projections
   private Point3d[] myPnts;
   private Point2d[] myXY;
   private int[][] myTris;

   /**
    * Default minimum cosine between the normal of a front face and the
    * sweep direction. See {@link #EnvelopeSweep(PolygonalMesh,Vector3d,
    * double)}.
    */
   public static final double DEFAULT_MIN_FRONT_COS = 1e-3;

   private double myMinFrontCos = DEFAULT_MIN_FRONT_COS;
   private int[] myFaceClass;
   private int myNumFront;
   private int myNumBack;
   private int myNumVertical;

   // Edges. Edge e joins vertices myEdgeVtxs[2e] and myEdgeVtxs[2e+1]. It
   // appears in that direction in face myEdgeFaces[2e], and in the opposite
   // direction in face myEdgeFaces[2e+1], which is -1 if the edge is open.
   private int[] myEdgeVtxs;
   private int[] myEdgeFaces;
   private int myNumEdges;
   // edge index for each face side: side k of face f, from vertex k to
   // vertex (k+1)%3, is edge myFaceEdges[3f+k]
   private int[] myFaceEdges;

   // Silhouette edges, each directed so that its front face lies to the
   // left of its projection
   private ArrayList<int[]> mySilhouette;
   private boolean[] myIsSilhouette;

   // ---- overlay of silhouette edges on front edges (phase 3) ----

   // Overlay nodes, before merging: nodes 0 to nv-1 are the B vertices, and
   // node nv+k is the k-th crossing, between edges myCrossEdges[2k] and
   // myCrossEdges[2k+1].
   private int[] myCrossEdges;
   private int myNumCrossings;
   private int myNumCandidatePairs;
   // overlay point for each node, after merging coincident nodes
   private int[] myNodePoint;
   private int myNumPoints;
   // 2D position of each overlay point
   private Point2d[] myPointXY;
   // for each front edge, the overlay points along it, from end 0 to end 1,
   // including its end points. null for edges that are not front edges.
   private int[][] myEdgePoints;
   // pairs of edges whose projections overlap collinearly with positive
   // length, as {e0, e1}
   private ArrayList<int[]> myCollinearPairs;
   // root node of each overlay point. This is a vertex if any of the
   // point's nodes is one, since union() keeps the smaller root.
   private int[] myPointNode;
   // bound on the error of each overlay point position; 0 for vertices
   private double[] myPointRadius;
   // exact homogeneous coordinates (X, Y, W) of each overlay point,
   // computed when needed
   private BigDecimal[][] myPointHom;

   private static final double EPS = 0x1p-53; // unit round-off

   // ---- face splits (phase 4) ----
   private FaceSplit[] myFaceSplits;
   private int myNumSplitFailures;

   // ---- visibility (phase 5) ----
   private double mySize; // maximum extent of B
   private int myNumComponents;
   private int myNumWeakProbes;
   private double myMinProbeRadius;

   // ---- solid construction (phase 6) ----
   // rotation from frame F to world, or null if points were given in F
   private RotationMatrix3d myR;
   // target maximum length of wall edges along z; <= 0 means use the mean
   // edge length of B
   private double myMaxWallEdgeLength = -1;
   private double myCapSpacing = -1;
   private int myNumOverlapErrors;
   private int myNumWalls;
   private int myNumZeroWalls;
   private int myNumCapFailures;
   private int myNumPanelRuns;  // walls built from several panels
   private int myNumPanelRunFailures;
   // relative tolerance for rim points to be collinear in a rim run
   private static final double RUN_COLLINEAR_TOL = 1e-11;
   // maximum width of filled rim notches; <= 0 disables filling
   private double myNotchWidth = 0;
   private boolean[] myExcluded; // faces never classified as FRONT
   private int myNumNotchFills;
   // minimum turn at a rim notch for it to be filled
   private static final double MIN_NOTCH_TURN = Math.toRadians (45);
   private int[] myProbeFaces;
   private Point2d[] myProbePoints;

   // A probe whose inradius is below this fraction of mySize is counted as
   // weak, since its classification may be unreliable
   private static final double WEAK_PROBE_FRAC = 1e-9;
   // tolerances, relative to mySize, for point-in-face and height tests
   private static final double INSIDE_TOL = 1e-12;
   private static final double HEIGHT_TOL_FRAC = 1e-10;

   /**
    * Creates an EnvelopeSweep for mesh B moving along u, using {@link
    * #DEFAULT_MIN_FRONT_COS} as the minimum cosine for front faces. The
    * mesh is triangulated if necessary.
    *
    * @param meshB closed mesh to be swept
    * @param u sweep direction
    */
   public EnvelopeSweep (PolygonalMesh meshB, Vector3d u) {
      this (meshB, u, DEFAULT_MIN_FRONT_COS);
   }

   /**
    * Creates an EnvelopeSweep for mesh B moving along u, with a minimum
    * value for the cosine between the normal of a front face and u. The
    * mesh is triangulated if necessary.
    *
    * @param meshB closed mesh to be swept
    * @param u sweep direction
    * @param minFrontCos front faces whose normals have a cosine with u that
    * is {@code <=} this value are classified as {@link #VERTICAL}. A value
    * of 0 means that the classification depends only on the exact sign of
    * the projected area, but this can produce many sliver front faces on
    * walls that are vertical to within round-off.
    */
   public EnvelopeSweep (
      PolygonalMesh meshB, Vector3d u, double minFrontCos) {
      myMinFrontCos = minFrontCos;
      RotationMatrix3d R = new RotationMatrix3d();
      Vector3d dir = new Vector3d (u);
      dir.normalize();
      R.setZDirection (dir);
      myR = R;
      PolygonalMesh mesh = meshB;
      if (!mesh.isTriangular()) {
         mesh = meshB.copy();
         mesh.triangulate();
      }
      ArrayList<Vertex3d> verts = mesh.getVertices();
      Point3d[] pnts = new Point3d[verts.size()];
      for (int i=0; i<pnts.length; i++) {
         Point3d p = new Point3d();
         verts.get(i).getWorldPoint (p);
         R.mulTranspose (p, p);
         pnts[i] = p;
      }
      ArrayList<Face> faces = mesh.getFaces();
      int[][] tris = new int[faces.size()][];
      for (int fi=0; fi<tris.length; fi++) {
         tris[fi] = faces.get(fi).getVertexIndices();
      }
      build (pnts, tris);
   }

   /**
    * Creates an EnvelopeSweep for a triangular mesh whose vertex positions
    * are already given in frame F, with z parallel to the sweep direction,
    * using {@link #DEFAULT_MIN_FRONT_COS} as the minimum cosine for front
    * faces. Triangles must be counterclockwise about their outward normals.
    *
    * @param pnts vertex positions in frame F. These are referenced, not
    * copied.
    * @param tris vertex indices of each triangle
    */
   public EnvelopeSweep (Point3d[] pnts, int[][] tris) {
      build (pnts, tris);
   }

   /**
    * Creates an EnvelopeSweep for a triangular mesh whose vertex positions
    * are already given in frame F, with a minimum value for the cosine
    * between the normal of a front face and the z axis. See {@link
    * #EnvelopeSweep(PolygonalMesh,Vector3d,double)}.
    *
    * @param pnts vertex positions in frame F. These are referenced, not
    * copied.
    * @param tris vertex indices of each triangle
    * @param minFrontCos minimum cosine for front faces
    */
   public EnvelopeSweep (Point3d[] pnts, int[][] tris, double minFrontCos) {
      myMinFrontCos = minFrontCos;
      build (pnts, tris);
   }

   /**
    * Creates an EnvelopeSweep for a triangular mesh whose vertex positions
    * are already given in frame F, as for {@link
    * #EnvelopeSweep(Point3d[],int[][],double)}, and with a set of faces that
    * are never classified as {@link #FRONT}. Such faces are classified as
    * {@link #VERTICAL} instead. Removing faces from the front set is safe
    * (see the class documentation). The envelope then includes walls
    * descending from the boundary of the excluded region, and is unchanged
    * at any (x, y) not covered by the projection of an excluded face.
    *
    * @param pnts vertex positions in frame F. These are referenced, not
    * copied.
    * @param tris vertex indices of each triangle
    * @param minFrontCos minimum cosine for front faces
    * @param excluded if non-null, faces i for which excluded[i] is
    * {@code true} are never front faces
    */
   public EnvelopeSweep (
      Point3d[] pnts, int[][] tris, double minFrontCos, boolean[] excluded) {
      myMinFrontCos = minFrontCos;
      myExcluded = excluded;
      build (pnts, tris);
   }

   private void build (Point3d[] pnts, int[][] tris) {
      myPnts = pnts;
      myTris = tris;
      myXY = new Point2d[pnts.length];
      Point3d pmin = new Point3d (
         Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
         Double.POSITIVE_INFINITY);
      Point3d pmax = new Point3d (
         Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY,
         Double.NEGATIVE_INFINITY);
      for (int i=0; i<pnts.length; i++) {
         myXY[i] = new Point2d (pnts[i].x, pnts[i].y);
         pmin.min (pnts[i]);
         pmax.max (pnts[i]);
      }
      mySize = (pnts.length > 0 ? pmax.distance (pmin) : 0);
      classifyFaces();
      buildEdges();
      findSilhouette();
   }

   private void classifyFaces() {
      int nf = myTris.length;
      myFaceClass = new int[nf];
      myNumFront = 0;
      myNumBack = 0;
      myNumVertical = 0;
      for (int fi=0; fi<nf; fi++) {
         int[] tri = myTris[fi];
         if (tri.length != 3) {
            throw new IllegalArgumentException (
               "face "+fi+" is not a triangle");
         }
         int c = RobustPreds.orient2d (
            myXY[tri[0]], myXY[tri[1]], myXY[tri[2]]);
         if (c == FRONT && myMinFrontCos > 0 &&
             normalCosZ (tri) <= myMinFrontCos) {
            c = VERTICAL;
         }
         if (c == FRONT && myExcluded != null && myExcluded[fi]) {
            c = VERTICAL;
         }
         myFaceClass[fi] = c;
         if (c == FRONT) {
            myNumFront++;
         }
         else if (c == BACK) {
            myNumBack++;
         }
         else {
            myNumVertical++;
         }
      }
   }

   /**
    * Returns the cosine between the normal of a triangle and the z axis.
    */
   private double normalCosZ (int[] tri) {
      Point3d p0 = myPnts[tri[0]];
      Point3d p1 = myPnts[tri[1]];
      Point3d p2 = myPnts[tri[2]];
      double ux = p1.x-p0.x, uy = p1.y-p0.y, uz = p1.z-p0.z;
      double vx = p2.x-p0.x, vy = p2.y-p0.y, vz = p2.z-p0.z;
      double nx = uy*vz - uz*vy;
      double ny = uz*vx - ux*vz;
      double nz = ux*vy - uy*vx;
      double mag = Math.sqrt (nx*nx + ny*ny + nz*nz);
      return mag > 0 ? nz/mag : 0;
   }

   /**
    * Returns the minimum cosine for front faces. See {@link
    * #EnvelopeSweep(PolygonalMesh,Vector3d,double)}.
    */
   public double getMinFrontCos() {
      return myMinFrontCos;
   }

   private void buildEdges() {
      int nf = myTris.length;
      HashMap<Long,Integer> edgeMap = new HashMap<>();
      myFaceEdges = new int[3*nf];
      // at most 3*nf edges, if the mesh is open
      int[] vtxs = new int[6*nf];
      int[] faces = new int[6*nf];
      int ne = 0;
      long nv = myPnts.length;
      for (int fi=0; fi<nf; fi++) {
         int[] tri = myTris[fi];
         for (int k=0; k<3; k++) {
            int v0 = tri[k];
            int v1 = tri[(k+1)%3];
            long key = v0 < v1 ? v0*nv + v1 : v1*nv + v0;
            Integer e = edgeMap.get (key);
            if (e == null) {
               vtxs[2*ne] = v0;
               vtxs[2*ne+1] = v1;
               faces[2*ne] = fi;
               faces[2*ne+1] = -1;
               edgeMap.put (key, ne);
               myFaceEdges[3*fi+k] = ne;
               ne++;
            }
            else if (vtxs[2*e] == v1 && faces[2*e+1] == -1) {
               faces[2*e+1] = fi;
               myFaceEdges[3*fi+k] = e;
            }
            else {
               throw new IllegalArgumentException (
                  "edge ("+v0+","+v1+") is non-manifold or inconsistently "+
                  "oriented");
            }
         }
      }
      myNumEdges = ne;
      myEdgeVtxs = new int[2*ne];
      myEdgeFaces = new int[2*ne];
      System.arraycopy (vtxs, 0, myEdgeVtxs, 0, 2*ne);
      System.arraycopy (faces, 0, myEdgeFaces, 0, 2*ne);
   }

   private void findSilhouette() {
      mySilhouette = new ArrayList<>();
      myIsSilhouette = new boolean[myNumEdges];
      for (int e=0; e<myNumEdges; e++) {
         int f0 = myEdgeFaces[2*e];
         int f1 = myEdgeFaces[2*e+1];
         boolean front0 = (myFaceClass[f0] == FRONT);
         boolean front1 = (f1 != -1 && myFaceClass[f1] == FRONT);
         if (front0 != front1) {
            myIsSilhouette[e] = true;
            // direct the edge as it appears in its front face, which then
            // lies to its left in projection
            if (front0) {
               mySilhouette.add (
                  new int[] { myEdgeVtxs[2*e], myEdgeVtxs[2*e+1], e });
            }
            else {
               mySilhouette.add (
                  new int[] { myEdgeVtxs[2*e+1], myEdgeVtxs[2*e], e });
            }
         }
      }
   }

   /**
    * Returns the vertex positions in frame F.
    */
   public Point3d[] getPoints() {
      return myPnts;
   }

   /**
    * Returns the xy projections of the vertex positions.
    */
   public Point2d[] getProjectedPoints() {
      return myXY;
   }

   /**
    * Returns the vertex indices of each triangle.
    */
   public int[][] getTriangles() {
      return myTris;
   }

   /**
    * Returns the class of face fi: {@link #FRONT}, {@link #VERTICAL} or
    * {@link #BACK}.
    */
   public int getFaceClass (int fi) {
      return myFaceClass[fi];
   }

   public int numFrontFaces() {
      return myNumFront;
   }

   public int numBackFaces() {
      return myNumBack;
   }

   public int numVerticalFaces() {
      return myNumVertical;
   }

   public int numEdges() {
      return myNumEdges;
   }

   /**
    * Returns the vertex index of end k (0 or 1) of edge e.
    */
   public int getEdgeVertex (int e, int k) {
      return myEdgeVtxs[2*e+k];
   }

   /**
    * Returns face k (0 or 1) of edge e, where face 0 contains the edge in
    * the direction from end 0 to end 1, and face 1 contains it in the
    * opposite direction. Face 1 is -1 if the edge is open.
    */
   public int getEdgeFace (int e, int k) {
      return myEdgeFaces[2*e+k];
   }

   /**
    * Returns the edge for side k of face fi, which runs from vertex k to
    * vertex (k+1)%3.
    */
   public int getFaceEdge (int fi, int k) {
      return myFaceEdges[3*fi+k];
   }

   public boolean isSilhouette (int e) {
      return myIsSilhouette[e];
   }

   /**
    * Returns the silhouette edges, each as {v0, v1, e}, where e is the edge
    * index and (v0, v1) are its vertices, ordered so that the edge's front
    * face lies to the left of its projection.
    */
   public ArrayList<int[]> getSilhouetteEdges() {
      return mySilhouette;
   }

   /**
    * Checks that the directed silhouette edges form closed curves, in that
    * each vertex has as many incoming silhouette edges as outgoing ones.
    * This holds for a closed manifold mesh.
    *
    * @return the number of vertices for which the check fails
    */
   public int numUnbalancedSilhouetteVertices() {
      int[] balance = new int[myPnts.length];
      for (int[] se : mySilhouette) {
         balance[se[0]]++;
         balance[se[1]]--;
      }
      int nbad = 0;
      for (int b : balance) {
         if (b != 0) {
            nbad++;
         }
      }
      return nbad;
   }

   /**
    * Returns the total signed projected area of all faces, which is zero
    * for a closed mesh, to within round-off.
    */
   public double totalProjectedArea() {
      double sum = 0;
      for (int[] tri : myTris) {
         sum += 0.5*RobustPreds.orient2dFast (
            myXY[tri[0]].x, myXY[tri[0]].y, myXY[tri[1]].x, myXY[tri[1]].y,
            myXY[tri[2]].x, myXY[tri[2]].y);
      }
      return sum;
   }

   /**
    * Returns the total projected area of the front faces.
    */
   public double frontProjectedArea() {
      double sum = 0;
      for (int fi=0; fi<myTris.length; fi++) {
         if (myFaceClass[fi] == FRONT) {
            int[] tri = myTris[fi];
            sum += 0.5*RobustPreds.orient2dFast (
               myXY[tri[0]].x, myXY[tri[0]].y,
               myXY[tri[1]].x, myXY[tri[1]].y,
               myXY[tri[2]].x, myXY[tri[2]].y);
         }
      }
      return sum;
   }

   // ------------------------------------------------------------------
   // Phase 3: crossings of silhouette edges with front edges
   // ------------------------------------------------------------------

   /**
    * Returns {@code true} if edge e belongs to at least one front face.
    */
   public boolean isFrontEdge (int e) {
      int f0 = myEdgeFaces[2*e];
      int f1 = myEdgeFaces[2*e+1];
      return (myFaceClass[f0] == FRONT || (f1 != -1 && myFaceClass[f1] == FRONT));
   }

   /**
    * An event on an edge: either a B vertex lying in the edge's interior,
    * or a proper crossing with another edge.
    */
   private static class Event {
      boolean isCrossing;
      int vtx;     // vertex index, for a vertex event
      int other;   // other edge, for a crossing
      int node;    // overlay node

      Event (boolean isCrossing, int vtx, int other, int node) {
         this.isCrossing = isCrossing;
         this.vtx = vtx;
         this.other = other;
         this.node = node;
      }
   }

   /**
    * Uniform grid of segments in the xy plane, for finding the segments
    * whose bounding boxes overlap a given box.
    */
   private static class SegmentGrid {
      double x0, y0, h;
      int nx, ny;
      ArrayList<ArrayList<Integer>> cells;
      int[] stamps;
      int stamp = 0;

      SegmentGrid (double[][] boxes) {
         int n = boxes.length;
         double xlo = Double.POSITIVE_INFINITY, ylo = Double.POSITIVE_INFINITY;
         double xhi = Double.NEGATIVE_INFINITY, yhi = Double.NEGATIVE_INFINITY;
         double lsum = 0;
         for (double[] b : boxes) {
            xlo = Math.min (xlo, b[0]); ylo = Math.min (ylo, b[1]);
            xhi = Math.max (xhi, b[2]); yhi = Math.max (yhi, b[3]);
            lsum += Math.max (b[2]-b[0], b[3]-b[1]);
         }
         double w = Math.max (xhi-xlo, yhi-ylo);
         h = (n > 0 ? 2*lsum/n : 1);
         if (!(h > 0)) {
            h = (w > 0 ? w : 1);
         }
         // limit the number of cells
         h = Math.max (h, w/512);
         x0 = xlo;
         y0 = ylo;
         nx = Math.max (1, (int)((xhi-xlo)/h)+1);
         ny = Math.max (1, (int)((yhi-ylo)/h)+1);
         cells = new ArrayList<>(nx*ny);
         for (int i=0; i<nx*ny; i++) {
            cells.add (null);
         }
         stamps = new int[n];
         for (int k=0; k<n; k++) {
            double[] b = boxes[k];
            int i0 = xcell(b[0]), i1 = xcell(b[2]);
            int j0 = ycell(b[1]), j1 = ycell(b[3]);
            for (int i=i0; i<=i1; i++) {
               for (int j=j0; j<=j1; j++) {
                  ArrayList<Integer> cell = cells.get (i+j*nx);
                  if (cell == null) {
                     cell = new ArrayList<>();
                     cells.set (i+j*nx, cell);
                  }
                  cell.add (k);
               }
            }
         }
      }

      int xcell (double x) {
         return Math.max (0, Math.min (nx-1, (int)Math.floor ((x-x0)/h)));
      }

      int ycell (double y) {
         return Math.max (0, Math.min (ny-1, (int)Math.floor ((y-y0)/h)));
      }

      /**
       * Collects the segments whose cells overlap box b. The caller must
       * still check the actual bounding boxes.
       */
      void find (ArrayList<Integer> found, double[] b) {
         found.clear();
         stamp++;
         int i0 = xcell(b[0]), i1 = xcell(b[2]);
         int j0 = ycell(b[1]), j1 = ycell(b[3]);
         for (int i=i0; i<=i1; i++) {
            for (int j=j0; j<=j1; j++) {
               ArrayList<Integer> cell = cells.get (i+j*nx);
               if (cell != null) {
                  for (int k : cell) {
                     if (stamps[k] != stamp) {
                        stamps[k] = stamp;
                        found.add (k);
                     }
                  }
               }
            }
         }
      }
   }

   private double[] edgeBox (int e) {
      Point2d a = myXY[myEdgeVtxs[2*e]];
      Point2d b = myXY[myEdgeVtxs[2*e+1]];
      return new double[] {
         Math.min(a.x,b.x), Math.min(a.y,b.y),
         Math.max(a.x,b.x), Math.max(a.y,b.y) };
   }

   private static boolean boxesOverlap (double[] b0, double[] b1) {
      return (b0[0] <= b1[2] && b1[0] <= b0[2] &&
              b0[1] <= b1[3] && b1[1] <= b0[3]);
   }

   /**
    * Hash key for an exact 2D position. Adding 0.0 maps -0.0 to 0.0, so
    * that equality matches that of ==.
    */
   private static final class XYKey {
      final double x, y;

      XYKey (Point2d p) {
         x = p.x + 0.0;
         y = p.y + 0.0;
      }

      public boolean equals (Object obj) {
         if (!(obj instanceof XYKey)) {
            return false;
         }
         XYKey k = (XYKey)obj;
         return x == k.x && y == k.y;
      }

      public int hashCode() {
         long bits = Double.doubleToLongBits(x)*31 + Double.doubleToLongBits(y);
         return (int)(bits ^ (bits >>> 32));
      }
   }

   private static boolean xyEqual (Point2d p, Point2d q) {
      return p.x == q.x && p.y == q.y;
   }

   /**
    * Returns {@code true} if p lies strictly inside the projection of
    * segment (a,b), i.e., on it but not at either end.
    */
   private static boolean inInterior (Point2d p, Point2d a, Point2d b) {
      return (!xyEqual (p, a) && !xyEqual (p, b) &&
              RobustPreds.onSegment2d (p, a, b));
   }

   // union-find over overlay nodes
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
         // keep the smaller root, so that vertices represent their points
         if (ri < rj) {
            myParent[rj] = ri;
         }
         else {
            myParent[ri] = rj;
         }
      }
   }

   /**
    * Finds all intersections between the projections of silhouette edges
    * and front edges, and builds the overlay points along each front edge.
    */
   public void computeOverlay() {
      computeOverlay (/*useGrid=*/true);
   }

   /**
    * Implements {@link #computeOverlay()}. If {@code useGrid} is false,
    * all pairs are tested, which is used for testing.
    */
   void computeOverlay (boolean useGrid) {
      int nv = myPnts.length;
      int ne = myNumEdges;

      ArrayList<Integer> frontEdges = new ArrayList<>();
      for (int e=0; e<ne; e++) {
         if (isFrontEdge (e)) {
            frontEdges.add (e);
         }
      }
      int ns = mySilhouette.size();
      double[][] silBoxes = new double[ns][];
      for (int k=0; k<ns; k++) {
         silBoxes[k] = edgeBox (mySilhouette.get(k)[2]);
      }

      @SuppressWarnings("unchecked")
      ArrayList<Event>[] events = new ArrayList[ne];
      HashMap<Long,Integer> crossMap = new HashMap<>();
      ArrayList<Integer> crossEdges = new ArrayList<>();
      myCollinearPairs = new ArrayList<>();
      myNumCandidatePairs = 0;

      SegmentGrid grid = useGrid ? new SegmentGrid (silBoxes) : null;
      ArrayList<Integer> found = new ArrayList<>();
      for (int f : frontEdges) {
         double[] fbox = edgeBox (f);
         if (useGrid) {
            grid.find (found, fbox);
         }
         else {
            found.clear();
            for (int k=0; k<ns; k++) {
               found.add (k);
            }
         }
         for (int k : found) {
            int s = mySilhouette.get(k)[2];
            if (s == f || (isSilhouette(f) && s > f)) {
               // silhouette pairs are tested once, with s < f
               continue;
            }
            if (!boxesOverlap (fbox, silBoxes[k])) {
               continue;
            }
            myNumCandidatePairs++;
            testPair (s, f, events, crossMap, crossEdges);
         }
      }
      myNumCrossings = crossEdges.size()/2;
      myCrossEdges = new int[crossEdges.size()];
      for (int i=0; i<myCrossEdges.length; i++) {
         myCrossEdges[i] = crossEdges.get(i);
      }

      // merge nodes: vertices with identical projections, and events that
      // coincide along an edge
      int nnodes = nv + myNumCrossings;
      myParent = new int[nnodes];
      for (int i=0; i<nnodes; i++) {
         myParent[i] = i;
      }
      HashMap<XYKey,Integer> xyMap = new HashMap<>();
      for (int e : frontEdges) {
         for (int k=0; k<2; k++) {
            int v = myEdgeVtxs[2*e+k];
            XYKey key = new XYKey (myXY[v]);
            Integer w = xyMap.get (key);
            if (w == null) {
               xyMap.put (key, v);
            }
            else if (w != v) {
               union (v, w);
            }
         }
      }
      @SuppressWarnings("unchecked")
      ArrayList<Event>[] sorted = new ArrayList[ne];
      for (int e : frontEdges) {
         if (events[e] != null) {
            sorted[e] = sortEvents (e, events[e]);
         }
      }

      // assign overlay points
      myNodePoint = new int[nnodes];
      Arrays.fill (myNodePoint, -1);
      myNumPoints = 0;
      ArrayList<Point2d> pointXY = new ArrayList<>();
      ArrayList<Integer> pointNode = new ArrayList<>();
      ArrayList<Double> pointRadius = new ArrayList<>();
      for (int i=0; i<nnodes; i++) {
         int r = find (i);
         if (myNodePoint[r] == -1) {
            myNodePoint[r] = myNumPoints++;
            Point2d pos = new Point2d();
            pointRadius.add (computeNodePosition (pos, r));
            pointXY.add (pos);
            pointNode.add (r);
         }
         myNodePoint[i] = myNodePoint[r];
      }
      myPointXY = pointXY.toArray (new Point2d[0]);
      myPointNode = new int[myNumPoints];
      myPointRadius = new double[myNumPoints];
      for (int i=0; i<myNumPoints; i++) {
         myPointNode[i] = pointNode.get(i);
         myPointRadius[i] = pointRadius.get(i);
      }
      myPointHom = new BigDecimal[myNumPoints][];

      // overlay points along each front edge
      myEdgePoints = new int[ne][];
      for (int e : frontEdges) {
         ArrayList<Integer> pts = new ArrayList<>();
         pts.add (myNodePoint[myEdgeVtxs[2*e]]);
         if (sorted[e] != null) {
            for (Event ev : sorted[e]) {
               int pi = myNodePoint[ev.node];
               if (pi != pts.get(pts.size()-1)) {
                  pts.add (pi);
               }
            }
         }
         int pend = myNodePoint[myEdgeVtxs[2*e+1]];
         if (pend != pts.get(pts.size()-1)) {
            pts.add (pend);
         }
         int[] arr = new int[pts.size()];
         for (int i=0; i<arr.length; i++) {
            arr[i] = pts.get(i);
         }
         myEdgePoints[e] = arr;
      }
      myParent = null;
   }

   /**
    * Tests silhouette edge s against front edge f, and records any events.
    */
   private void testPair (
      int s, int f, ArrayList<Event>[] events,
      HashMap<Long,Integer> crossMap, ArrayList<Integer> crossEdges) {

      int sa = myEdgeVtxs[2*s], sb = myEdgeVtxs[2*s+1];
      int fa = myEdgeVtxs[2*f], fb = myEdgeVtxs[2*f+1];
      Point2d a = myXY[sa], b = myXY[sb];
      Point2d c = myXY[fa], d = myXY[fb];
      int rel = RobustPreds.intersectSegments2d (a, b, c, d);
      if (rel == RobustPreds.SEG_DISJOINT) {
         return;
      }
      if (rel == RobustPreds.SEG_CROSSING) {
         long key = (long)Math.min(s,f)*myNumEdges + Math.max(s,f);
         if (crossMap.get (key) == null) {
            int k = crossEdges.size()/2;
            crossMap.put (key, k);
            crossEdges.add (Math.min(s,f));
            crossEdges.add (Math.max(s,f));
            int node = myPnts.length + k;
            addEvent (events, s, new Event (true, -1, f, node));
            addEvent (events, f, new Event (true, -1, s, node));
         }
         return;
      }
      // touching or collinear: endpoints lying strictly inside the other
      // segment give vertex events
      if (inInterior (a, c, d)) {
         addVertexEvent (events, f, sa);
      }
      if (inInterior (b, c, d)) {
         addVertexEvent (events, f, sb);
      }
      if (inInterior (c, a, b)) {
         addVertexEvent (events, s, fa);
      }
      if (inInterior (d, a, b)) {
         addVertexEvent (events, s, fb);
      }
      if (rel == RobustPreds.SEG_COLLINEAR) {
         // record the pair if the overlap has positive length, which is the
         // case unless the segments meet only at an end point
         int n = 0;
         if (RobustPreds.onSegment2d (c, a, b)) n++;
         if (RobustPreds.onSegment2d (d, a, b)) n++;
         if (inInterior (a, c, d)) n++;
         if (inInterior (b, c, d)) n++;
         boolean pointOnly =
            (n == 1 && (xyEqual(a,c) || xyEqual(a,d) ||
                        xyEqual(b,c) || xyEqual(b,d)));
         if (!pointOnly) {
            myCollinearPairs.add (new int[] { Math.min(s,f), Math.max(s,f) });
         }
      }
   }

   private void addEvent (ArrayList<Event>[] events, int e, Event ev) {
      if (events[e] == null) {
         events[e] = new ArrayList<>();
      }
      events[e].add (ev);
   }

   private void addVertexEvent (ArrayList<Event>[] events, int e, int v) {
      if (events[e] == null) {
         events[e] = new ArrayList<>();
      }
      for (Event ev : events[e]) {
         if (!ev.isCrossing && ev.vtx == v) {
            return;
         }
      }
      events[e].add (new Event (false, v, -1, v));
   }

   /**
    * Sorts the events on edge e from end 0 to end 1, using exact
    * comparisons, and merges the nodes of coincident events.
    */
   private ArrayList<Event> sortEvents (int e, ArrayList<Event> evs) {
      final Point2d a = myXY[myEdgeVtxs[2*e]];
      final Point2d b = myXY[myEdgeVtxs[2*e+1]];
      ArrayList<Event> sorted = new ArrayList<>(evs);
      Comparator<Event> cmp = new Comparator<Event>() {
         public int compare (Event e0, Event e1) {
            return compareEvents (a, b, e0, e1);
         }
      };
      Collections.sort (sorted, cmp);
      for (int i=1; i<sorted.size(); i++) {
         if (cmp.compare (sorted.get(i-1), sorted.get(i)) == 0) {
            union (sorted.get(i-1).node, sorted.get(i).node);
         }
      }
      return sorted;
   }

   private int compareEvents (Point2d a, Point2d b, Event e0, Event e1) {
      if (e0.isCrossing) {
         Point2d c0 = myXY[myEdgeVtxs[2*e0.other]];
         Point2d c1 = myXY[myEdgeVtxs[2*e0.other+1]];
         if (e1.isCrossing) {
            Point2d d0 = myXY[myEdgeVtxs[2*e1.other]];
            Point2d d1 = myXY[myEdgeVtxs[2*e1.other+1]];
            return RobustPreds.compareCrossingsAlong2d (a, b, c0, c1, d0, d1);
         }
         else {
            return RobustPreds.compareCrossingToPoint2d (
               a, b, c0, c1, myXY[e1.vtx]);
         }
      }
      else {
         if (e1.isCrossing) {
            Point2d d0 = myXY[myEdgeVtxs[2*e1.other]];
            Point2d d1 = myXY[myEdgeVtxs[2*e1.other+1]];
            return -RobustPreds.compareCrossingToPoint2d (
               a, b, d0, d1, myXY[e0.vtx]);
         }
         else {
            return RobustPreds.comparePointsAlong2d (
               a, b, myXY[e0.vtx], myXY[e1.vtx]);
         }
      }
   }

   /**
    * Computes the 2D position of a root overlay node, and returns a bound
    * on its error. A vertex gives its exact projection, with error 0. A
    * crossing gives a computed point, clamped to the bounding boxes of both
    * edges.
    */
   private double computeNodePosition (Point2d x, int node) {
      int nv = myPnts.length;
      if (node < nv) {
         x.set (myXY[node]);
         return 0;
      }
      int k = node - nv;
      int s = myCrossEdges[2*k];
      int f = myCrossEdges[2*k+1];
      Point2d a = myXY[myEdgeVtxs[2*s]];
      Point2d b = myXY[myEdgeVtxs[2*s+1]];
      Point2d c0 = myXY[myEdgeVtxs[2*f]];
      Point2d c1 = myXY[myEdgeVtxs[2*f+1]];
      RobustPreds.crossingPoint2d (x, a, b, c0, c1);
      // When the edges are nearly parallel, the computed point can lie
      // well outside edge f along its direction. The true point lies in the
      // intersection of the edges' bounding boxes, so clamping to it can
      // only reduce the error in each coordinate.
      double[] bs = edgeBox (s);
      double[] bf = edgeBox (f);
      double xlo = Math.max(bs[0],bf[0]), xhi = Math.min(bs[2],bf[2]);
      double ylo = Math.max(bs[1],bf[1]), yhi = Math.min(bs[3],bf[3]);
      x.x = Math.max (xlo, Math.min (xhi, x.x));
      x.y = Math.max (ylo, Math.min (yhi, x.y));
      double boxDiag = Math.hypot (xhi-xlo, yhi-ylo);

      // Error bound. crossingPoint2d computes t = A/(A-B), with A and B the
      // orientations of a and b relative to (c0,c1), evaluated relative to
      // c0 as below. t is monotone in A and B, so its error is bounded by
      // its deviation at the corners of their error intervals.
      double[] eb = new double[1];
      double A = orientRelative (c0, c1, a, eb);
      double eA = eb[0];
      double B = orientRelative (c0, c1, b, eb);
      double eB = eb[0];
      if (Math.abs(A) <= eA || Math.abs(B) <= eB ||
          Math.abs(A-B) <= eA+eB) {
         return boxDiag;
      }
      double t = A/(A-B);
      double dt = 0;
      for (int i=-1; i<=1; i+=2) {
         for (int j=-1; j<=1; j+=2) {
            double Ai = A + i*eA;
            double Bj = B + j*eB;
            dt = Math.max (dt, Math.abs (Ai/(Ai-Bj) - t));
         }
      }
      dt += 4*EPS;
      double r = dt*a.distance(b) + 4*EPS*(
         Math.abs(a.x) + Math.abs(a.y) + Math.abs(b.x) + Math.abs(b.y));
      return Math.min (2*r, boxDiag);
   }

   /**
    * Computes orient(c0,c1,p), evaluated relative to c0 as in {@link
    * RobustPreds#crossingPoint2d}, and stores a bound on its error in
    * eb[0].
    */
   private static double orientRelative (
      Point2d c0, Point2d c1, Point2d p, double[] eb) {
      double l = (c1.x-c0.x)*(p.y-c0.y);
      double r = (c1.y-c0.y)*(p.x-c0.x);
      eb[0] = 5*EPS*(Math.abs(l) + Math.abs(r));
      return l - r;
   }

   /**
    * Returns the number of crossing nodes found by {@link #computeOverlay}.
    */
   public int numCrossings() {
      return myNumCrossings;
   }

   /**
    * Returns edge k (0 or 1) of crossing i.
    */
   public int getCrossingEdge (int i, int k) {
      return myCrossEdges[2*i+k];
   }

   /**
    * Returns the number of silhouette/front edge pairs whose bounding boxes
    * overlapped, in the last call to {@link #computeOverlay}.
    */
   public int numCandidatePairs() {
      return myNumCandidatePairs;
   }

   /**
    * Returns the number of overlay points.
    */
   public int numPoints() {
      return myNumPoints;
   }

   /**
    * Returns the 2D position of overlay point i. Points derived from B
    * vertices are exact; crossing points are computed.
    */
   public Point2d getPointXY (int i) {
      return myPointXY[i];
   }

   /**
    * Returns the overlay point for B vertex v.
    */
   public int getVertexPoint (int v) {
      return myNodePoint[v];
   }

   /**
    * Returns the overlay point for crossing i.
    */
   public int getCrossingPoint (int i) {
      return myNodePoint[myPnts.length+i];
   }

   /**
    * Returns the overlay points along front edge e, ordered from end 0 to
    * end 1 and including the end points, or {@code null} if e is not a
    * front edge.
    */
   public int[] getEdgePoints (int e) {
      return myEdgePoints[e];
   }

   /**
    * Returns the pairs of edges, as {e0, e1}, whose projections overlap
    * collinearly with positive length.
    */
   public ArrayList<int[]> getCollinearPairs() {
      return myCollinearPairs;
   }

   /**
    * Returns a bound on the error of the position of overlay point i, which
    * is 0 if the position is exact.
    */
   public double getPointRadius (int i) {
      return myPointRadius[i];
   }

   // ------------------------------------------------------------------
   // Exact predicates on overlay points. A point is either a B vertex,
   // whose projection is exact, or a crossing of two edges, whose exact
   // position is rational in the input coordinates. Each predicate first
   // applies a floating-point filter that accounts for the error bounds of
   // the computed positions, and if that is inconclusive evaluates the
   // predicate exactly using homogeneous BigDecimal coordinates.
   // ------------------------------------------------------------------

   /**
    * Returns the exact homogeneous coordinates (X, Y, W) of overlay point
    * pi, whose position is (X/W, Y/W).
    */
   private BigDecimal[] pointHom (int pi) {
      BigDecimal[] h = myPointHom[pi];
      if (h == null) {
         int nv = myPnts.length;
         int node = myPointNode[pi];
         if (node < nv) {
            Point2d p = myXY[node];
            h = new BigDecimal[] {
               new BigDecimal(p.x), new BigDecimal(p.y), BigDecimal.ONE };
         }
         else {
            // X = (A b - B a)/(A - B), where A and B are the orientations of
            // a and b relative to (c0,c1)
            int k = node - nv;
            int s = myCrossEdges[2*k];
            int f = myCrossEdges[2*k+1];
            Point2d a = myXY[myEdgeVtxs[2*s]];
            Point2d b = myXY[myEdgeVtxs[2*s+1]];
            Point2d c0 = myXY[myEdgeVtxs[2*f]];
            Point2d c1 = myXY[myEdgeVtxs[2*f+1]];
            BigDecimal A = RobustPreds.orient2dBig (c0, c1, a);
            BigDecimal B = RobustPreds.orient2dBig (c0, c1, b);
            h = new BigDecimal[] {
               A.multiply(new BigDecimal(b.x)).subtract (
                  B.multiply(new BigDecimal(a.x))),
               A.multiply(new BigDecimal(b.y)).subtract (
                  B.multiply(new BigDecimal(a.y))),
               A.subtract (B) };
         }
         myPointHom[pi] = h;
      }
      return h;
   }

   /**
    * Returns the exact sign of the orientation of overlay points p, q, r: 1
    * if counterclockwise, -1 if clockwise, and 0 if collinear (including
    * when two of them are the same point).
    */
   int orientPoints (int p, int q, int r) {
      if (p == q || q == r || r == p) {
         return 0;
      }
      Point2d P = myPointXY[p];
      Point2d Q = myPointXY[q];
      Point2d R = myPointXY[r];
      double l = (P.x-R.x)*(Q.y-R.y);
      double rr = (P.y-R.y)*(Q.x-R.x);
      double det = l - rr;
      double rp = myPointRadius[p];
      double rq = myPointRadius[q];
      double rR = myPointRadius[r];
      // A radius of 0 means the position is exact. This is true for
      // vertices, and for crossings whose clamping box is a point.
      boolean exactPositions = (rp == 0 && rq == 0 && rR == 0);
      double bound = 5*EPS*(Math.abs(l) + Math.abs(rr));
      if (!exactPositions) {
         bound += (rp*Q.distance(R) + rq*P.distance(R) + rR*P.distance(Q) +
                   rp*rq + rq*rR + rR*rp);
      }
      if (det > 2*bound) {
         return 1;
      }
      else if (-det > 2*bound) {
         return -1;
      }
      if (exactPositions) {
         return RobustPreds.orient2d (P, Q, R);
      }
      BigDecimal[] hp = pointHom (p);
      BigDecimal[] hq = pointHom (q);
      BigDecimal[] hr = pointHom (r);
      BigDecimal d =
         hp[0].multiply (
            hq[1].multiply(hr[2]).subtract(hq[2].multiply(hr[1]))).subtract (
         hp[1].multiply (
            hq[0].multiply(hr[2]).subtract(hq[2].multiply(hr[0])))).add (
         hp[2].multiply (
            hq[0].multiply(hr[1]).subtract(hq[1].multiply(hr[0]))));
      return d.signum()*hp[2].signum()*hq[2].signum()*hr[2].signum();
   }

   /**
    * Compares coordinate {@code axis} (0 for x, 1 for y) of overlay points p
    * and q exactly.
    *
    * @return -1, 0 or 1 according to whether the coordinate of p is less
    * than, equal to, or greater than that of q
    */
   int compareCoord (int p, int q, int axis) {
      if (p == q) {
         return 0;
      }
      double xp = (axis == 0 ? myPointXY[p].x : myPointXY[p].y);
      double xq = (axis == 0 ? myPointXY[q].x : myPointXY[q].y);
      double rp = myPointRadius[p];
      double rq = myPointRadius[q];
      if (rp == 0 && rq == 0) {
         return xp < xq ? -1 : (xp > xq ? 1 : 0);
      }
      double d = xp - xq;
      double bound = rp + rq + 2*EPS*(Math.abs(xp) + Math.abs(xq));
      if (d > bound) {
         return 1;
      }
      else if (-d > bound) {
         return -1;
      }
      BigDecimal[] hp = pointHom (p);
      BigDecimal[] hq = pointHom (q);
      BigDecimal v =
         hp[axis].multiply(hq[2]).subtract (hq[axis].multiply(hp[2]));
      return v.signum()*hp[2].signum()*hq[2].signum();
   }

   /**
    * Returns {@code true} if overlay point w lies on the closed segment
    * between overlay points a and b. The test is exact.
    */
   boolean onSegmentPoints (int w, int a, int b) {
      if (w == a || w == b) {
         return true;
      }
      if (orientPoints (a, b, w) != 0) {
         return false;
      }
      // since w is collinear with (a,b), it lies on the segment if it lies
      // between a and b in both coordinates
      for (int axis=0; axis<2; axis++) {
         if (compareCoord (w, a, axis)*compareCoord (w, b, axis) > 0) {
            return false;
         }
      }
      return true;
   }

   // ------------------------------------------------------------------
   // Phase 4: splitting front faces into cells
   // ------------------------------------------------------------------

   /**
    * Describes how a front face is split into cells by the silhouette
    * pieces lying over it, and how the cells are triangulated. All points
    * are overlay point indices.
    */
   public static class FaceSplit {
      /**
       * Index of the face.
       */
      public int face;
      /**
       * Overlay points along the face boundary, counterclockwise, starting
       * at the face's first vertex.
       */
      public int[] boundary;
      /**
       * Silhouette pieces inside the face, as {p, q, s}, where p and q are
       * the end points and s is a silhouette edge containing the piece.
       */
      public ArrayList<int[]> innerEdges = new ArrayList<>();
      /**
       * Triangles, as counterclockwise triples of points.
       */
      public ArrayList<int[]> tris = new ArrayList<>();
      /**
       * Cell index for each triangle.
       */
      public ArrayList<Integer> triCells = new ArrayList<>();
      /**
       * Number of cells.
       */
      public int numCells;
      /**
       * Number of holes, i.e., inner boundary components of cells.
       */
      public int numHoles;
      /**
       * Description of the problem, if the split failed, or {@code null}.
       */
      public String error;
      /**
       * Whether each cell is visible, i.e., part of the envelope. Set by
       * {@link #computeVisibility}.
       */
      public boolean[] cellVisible;
      /**
       * Visibility component of each cell. Set by {@link
       * #computeVisibility}.
       */
      public int[] cellComponent;
      // directed triangle edge -> cell, built when needed
      HashMap<Long,Integer> edgeCells;
   }

   /**
    * Half-edges of the planar graph within one face. Half-edges 2i and
    * 2i+1 are twins. Each half-edge also stores the B vertices (sa, sb) of
    * the edge that supports it, ordered in its direction, so that its
    * direction can be evaluated exactly.
    */
   private static class HalfEdgeList {
      ArrayList<Integer> from = new ArrayList<>();
      ArrayList<Integer> to = new ArrayList<>();
      ArrayList<Integer> sa = new ArrayList<>();
      ArrayList<Integer> sb = new ArrayList<>();
      ArrayList<Boolean> boundary = new ArrayList<>();

      void add (int u, int v, int a, int b, boolean isBoundary) {
         from.add (u); to.add (v); sa.add (a); sb.add (b);
         boundary.add (isBoundary);
         from.add (v); to.add (u); sa.add (b); sb.add (a);
         boundary.add (false);
      }

      int size() {
         return from.size();
      }
   }

   /**
    * Splits every front face into cells and triangulates them. Calls
    * {@link #computeOverlay} first if necessary.
    */
   public void computeFaceSplits() {
      if (myEdgePoints == null) {
         computeOverlay();
      }
      int ns = mySilhouette.size();
      double[][] boxes = new double[ns][];
      for (int k=0; k<ns; k++) {
         boxes[k] = edgeBox (mySilhouette.get(k)[2]);
      }
      SegmentGrid grid = new SegmentGrid (boxes);
      int nf = myTris.length;
      myFaceSplits = new FaceSplit[nf];
      myNumSplitFailures = 0;
      ArrayList<Integer> found = new ArrayList<>();
      for (int fi=0; fi<nf; fi++) {
         if (myFaceClass[fi] == FRONT) {
            FaceSplit fs = splitFace (fi, grid, boxes, found);
            myFaceSplits[fi] = fs;
            if (fs.error != null) {
               myNumSplitFailures++;
            }
         }
      }
   }

   /**
    * Returns the split of face fi, or {@code null} if fi is not a front
    * face.
    */
   public FaceSplit getFaceSplit (int fi) {
      return myFaceSplits[fi];
   }

   /**
    * Returns the number of faces whose split failed in the last call to
    * {@link #computeFaceSplits}.
    */
   public int numSplitFailures() {
      return myNumSplitFailures;
   }

   private FaceSplit splitFace (
      int fi, SegmentGrid grid, double[][] silBoxes, ArrayList<Integer> found) {

      FaceSplit fs = new FaceSplit();
      fs.face = fi;
      int[] tri = myTris[fi];
      int[] P = new int[3];
      for (int k=0; k<3; k++) {
         P[k] = myNodePoint[tri[k]];
      }
      HalfEdgeList he = new HalfEdgeList();

      // boundary, counterclockwise
      ArrayList<Integer> bnd = new ArrayList<>();
      int[] sides = new int[3];
      for (int k=0; k<3; k++) {
         int e = myFaceEdges[3*fi+k];
         sides[k] = e;
         int[] pts = myEdgePoints[e];
         boolean fwd = (myEdgeVtxs[2*e] == tri[k]);
         int n = pts.length;
         for (int i=0; i<n-1; i++) {
            int u = fwd ? pts[i] : pts[n-1-i];
            int v = fwd ? pts[i+1] : pts[n-2-i];
            bnd.add (u);
            he.add (u, v, tri[k], tri[(k+1)%3], true);
         }
      }
      fs.boundary = new int[bnd.size()];
      for (int i=0; i<bnd.size(); i++) {
         fs.boundary[i] = bnd.get(i);
      }

      // silhouette pieces inside the face
      double[] tbox = new double[] {
         Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
         Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
      for (int k=0; k<3; k++) {
         Point2d p = myXY[tri[k]];
         tbox[0] = Math.min (tbox[0], p.x); tbox[1] = Math.min (tbox[1], p.y);
         tbox[2] = Math.max (tbox[2], p.x); tbox[3] = Math.max (tbox[3], p.y);
      }
      grid.find (found, tbox);
      HashSet<Long> edgeKeys = new HashSet<>();
      long np = myNumPoints;
      for (int k : found) {
         int s = mySilhouette.get(k)[2];
         if (s == sides[0] || s == sides[1] || s == sides[2]) {
            continue;
         }
         if (!boxesOverlap (tbox, silBoxes[k])) {
            continue;
         }
         int[] pts = myEdgePoints[s];
         for (int i=0; i<pts.length-1; i++) {
            int p = pts[i];
            int q = pts[i+1];
            if (!pointsOverlapBox (p, q, tbox)) {
               continue;
            }
            if (insideFace (P, p, q)) {
               long key = Math.min(p,q)*np + Math.max(p,q);
               if (edgeKeys.add (key)) {
                  // the points of s run from end 0 to end 1
                  he.add (p, q, myEdgeVtxs[2*s], myEdgeVtxs[2*s+1], false);
                  fs.innerEdges.add (new int[] { p, q, s });
               }
            }
         }
      }

      // sort the outgoing half-edges at each point counterclockwise
      int nhe = he.size();
      HashMap<Integer,ArrayList<Integer>> outgoing = new HashMap<>();
      for (int h=0; h<nhe; h++) {
         int u = he.from.get(h);
         ArrayList<Integer> list = outgoing.get (u);
         if (list == null) {
            list = new ArrayList<>();
            outgoing.put (u, list);
         }
         list.add (h);
      }
      final HalfEdgeList hef = he;
      Comparator<Integer> angular = new Comparator<Integer>() {
         public int compare (Integer h1, Integer h2) {
            return compareDirections (hef, h1, h2);
         }
      };
      int[] posInList = new int[nhe];
      for (ArrayList<Integer> list : outgoing.values()) {
         Collections.sort (list, angular);
         for (int i=0; i<list.size(); i++) {
            if (i > 0 && angular.compare (list.get(i-1), list.get(i)) == 0) {
               fs.error = "coincident edges at point "+he.from.get(list.get(i));
               return fs;
            }
            posInList[list.get(i)] = i;
         }
      }
      // next half-edge around each cycle, with the cycle's region on the
      // left: the outgoing half-edge at the head that is just clockwise
      // from the twin
      int[] next = new int[nhe];
      for (int h=0; h<nhe; h++) {
         int t = h^1;
         ArrayList<Integer> list = outgoing.get (he.to.get(h));
         int n = list.size();
         next[h] = list.get ((posInList[t]-1+n)%n);
      }

      // trace cycles
      boolean[] visited = new boolean[nhe];
      ArrayList<int[]> cells = new ArrayList<>();
      ArrayList<int[]> holes = new ArrayList<>();
      int numOuter = 0;
      for (int h0=0; h0<nhe; h0++) {
         if (visited[h0]) {
            continue;
         }
         ArrayList<Integer> verts = new ArrayList<>();
         boolean isOuter = false;
         int h = h0;
         int count = 0;
         do {
            visited[h] = true;
            verts.add (he.from.get(h));
            if ((h & 1) == 1 && he.boundary.get(h^1)) {
               isOuter = true;
            }
            h = next[h];
            if (++count > nhe) {
               fs.error = "cycle tracing did not terminate";
               return fs;
            }
         }
         while (h != h0);
         int[] cycle = new int[verts.size()];
         for (int i=0; i<cycle.length; i++) {
            cycle[i] = verts.get(i);
         }
         if (isOuter) {
            numOuter++;
            if (cycle.length != fs.boundary.length) {
               fs.error = "outer cycle differs from the boundary";
               return fs;
            }
            continue;
         }
         if (cycle.length < 3) {
            fs.error = "degenerate cycle of length "+cycle.length;
            return fs;
         }
         int orient = cycleOrientation (cycle);
         if (orient > 0) {
            cells.add (cycle);
         }
         else if (orient < 0) {
            holes.add (cycle);
         }
         else {
            fs.error = "cycle with zero turn at its extreme point";
            return fs;
         }
      }
      if (numOuter != 1) {
         fs.error = numOuter+" outer cycles";
         return fs;
      }
      fs.numCells = cells.size();
      fs.numHoles = holes.size();

      // assign holes to cells
      ArrayList<ArrayList<int[]>> cellHoles = new ArrayList<>();
      for (int c=0; c<cells.size(); c++) {
         cellHoles.add (new ArrayList<int[]>());
      }
      if (holes.size() > 0) {
         HashMap<Integer,Integer> comp = findComponents (he);
         double[] cellAreas = new double[cells.size()];
         for (int c=0; c<cells.size(); c++) {
            cellAreas[c] = Math.abs (approxArea (cells.get(c)));
         }
         for (int[] hole : holes) {
            int hcomp = comp.get (hole[0]);
            int best = -1;
            for (int c=0; c<cells.size(); c++) {
               int[] cell = cells.get(c);
               if (comp.get (cell[0]) == hcomp) {
                  continue;
               }
               if (pointInCycle (hole[0], cell) &&
                   (best == -1 || cellAreas[c] < cellAreas[best])) {
                  best = c;
               }
            }
            if (best == -1) {
               fs.error = "no cell contains a hole";
               return fs;
            }
            cellHoles.get(best).add (hole);
         }
      }

      // triangulate the cells
      for (int c=0; c<cells.size(); c++) {
         ArrayList<Integer> poly = new ArrayList<>();
         for (int v : cells.get(c)) {
            poly.add (v);
         }
         ArrayList<int[]> hlist = cellHoles.get(c);
         if (hlist.size() > 0) {
            poly = bridgeHoles (poly, hlist);
            if (poly == null) {
               fs.error = "could not bridge a hole in cell "+c;
               return fs;
            }
         }
         int ntris0 = fs.tris.size();
         if (!earClip (poly, fs.tris)) {
            fs.error = "ear clipping failed in cell "+c;
            return fs;
         }
         for (int i=ntris0; i<fs.tris.size(); i++) {
            fs.triCells.add (c);
         }
      }
      return fs;
   }

   /**
    * Returns {@code true} if the bounding box of points p and q, grown by
    * their error radii, overlaps box b.
    */
   private boolean pointsOverlapBox (int p, int q, double[] b) {
      Point2d pp = myPointXY[p];
      Point2d pq = myPointXY[q];
      double r = Math.max (myPointRadius[p], myPointRadius[q]);
      return (Math.min(pp.x,pq.x)-r <= b[2] && b[0] <= Math.max(pp.x,pq.x)+r &&
              Math.min(pp.y,pq.y)-r <= b[3] && b[1] <= Math.max(pp.y,pq.y)+r);
   }

   /**
    * Returns {@code true} if the open segment between points p and q, which
    * is known not to meet the boundary of the triangle with points P,
    * lies inside it. Along the segment, the orientation relative to each
    * side is linear, so the segment is inside if, for each side, the
    * orientations of p and q are non-negative and not both zero.
    */
   private boolean insideFace (int[] P, int p, int q) {
      for (int k=0; k<3; k++) {
         int gp = orientPoints (P[k], P[(k+1)%3], p);
         if (gp < 0) {
            return false;
         }
         int gq = orientPoints (P[k], P[(k+1)%3], q);
         if (gq < 0 || (gp == 0 && gq == 0)) {
            return false;
         }
      }
      return true;
   }

   /**
    * Compares the directions of half-edges h1 and h2 counterclockwise,
    * starting from the positive x axis. Directions are those of the
    * supporting B edges, so the comparison is exact.
    */
   private int compareDirections (HalfEdgeList he, int h1, int h2) {
      Point2d a1 = myXY[he.sa.get(h1)];
      Point2d b1 = myXY[he.sb.get(h1)];
      Point2d a2 = myXY[he.sa.get(h2)];
      Point2d b2 = myXY[he.sb.get(h2)];
      int c1 = halfPlane (a1, b1);
      int c2 = halfPlane (a2, b2);
      if (c1 != c2) {
         return c1 - c2;
      }
      return -RobustPreds.crossDirections2d (a1, b1, a2, b2);
   }

   /**
    * Returns 0 if the direction from a to b has an angle in [0, 180)
    * degrees, and 1 if it lies in [180, 360).
    */
   private static int halfPlane (Point2d a, Point2d b) {
      if (b.y > a.y) {
         return 0;
      }
      else if (b.y < a.y) {
         return 1;
      }
      else {
         return b.x > a.x ? 0 : 1;
      }
   }

   /**
    * Returns the orientation of a cycle: the turn at its lowest (and then
    * leftmost) point, which is positive for a counterclockwise cycle.
    */
   private int cycleOrientation (int[] cycle) {
      int n = cycle.length;
      int imin = 0;
      for (int i=1; i<n; i++) {
         int cy = compareCoord (cycle[i], cycle[imin], 1);
         if (cy < 0 || (cy == 0 && compareCoord (cycle[i], cycle[imin], 0) < 0)) {
            imin = i;
         }
      }
      return orientPoints (
         cycle[(imin-1+n)%n], cycle[imin], cycle[(imin+1)%n]);
   }

   /**
    * Labels the points of the graph by connected component.
    */
   private HashMap<Integer,Integer> findComponents (HalfEdgeList he) {
      HashMap<Integer,Integer> parent = new HashMap<>();
      for (int h=0; h<he.size(); h++) {
         parent.put (he.from.get(h), he.from.get(h));
      }
      for (int h=0; h<he.size(); h+=2) {
         int ru = findRoot (parent, he.from.get(h));
         int rv = findRoot (parent, he.to.get(h));
         if (ru != rv) {
            parent.put (ru, rv);
         }
      }
      HashMap<Integer,Integer> comp = new HashMap<>();
      for (int u : parent.keySet()) {
         comp.put (u, findRoot (parent, u));
      }
      return comp;
   }

   private static int findRoot (HashMap<Integer,Integer> parent, int u) {
      int r = u;
      while (parent.get(r) != r) {
         r = parent.get(r);
      }
      return r;
   }

   private double approxArea (int[] cycle) {
      double a = 0;
      for (int i=0; i<cycle.length; i++) {
         Point2d p = myPointXY[cycle[i]];
         Point2d q = myPointXY[cycle[(i+1)%cycle.length]];
         a += p.x*q.y - p.y*q.x;
      }
      return a/2;
   }

   /**
    * Returns {@code true} if point h lies inside the cycle, using an exact
    * winding number test. h must not lie on the cycle.
    */
   private boolean pointInCycle (int h, int[] cycle) {
      int wn = 0;
      int n = cycle.length;
      for (int i=0; i<n; i++) {
         int a = cycle[i];
         int b = cycle[(i+1)%n];
         int ya = compareCoord (a, h, 1);
         int yb = compareCoord (b, h, 1);
         if (ya <= 0) {
            if (yb > 0 && orientPoints (a, b, h) > 0) {
               wn++;
            }
         }
         else {
            if (yb <= 0 && orientPoints (a, b, h) < 0) {
               wn--;
            }
         }
      }
      return wn != 0;
   }

   /**
    * Joins the holes of a cell to its outer polygon by bridges, producing a
    * single weakly simple polygon. Holes are processed in decreasing order
    * of their rightmost points, each bridged from its rightmost point M to
    * a visible point of the polygon built so far.
    *
    * @return the merged polygon, or {@code null} if a bridge could not be
    * found
    */
   private ArrayList<Integer> bridgeHoles (
      ArrayList<Integer> poly, ArrayList<int[]> holes) {

      final int[] right = new int[holes.size()];
      Integer[] order = new Integer[holes.size()];
      for (int k=0; k<holes.size(); k++) {
         int[] hole = holes.get(k);
         int mi = 0;
         for (int i=1; i<hole.length; i++) {
            if (compareCoord (hole[i], hole[mi], 0) > 0) {
               mi = i;
            }
         }
         right[k] = mi;
         order[k] = k;
      }
      final ArrayList<int[]> fholes = holes;
      java.util.Arrays.sort (order, new Comparator<Integer>() {
         public int compare (Integer k0, Integer k1) {
            return compareCoord (
               fholes.get(k1)[right[k1]], fholes.get(k0)[right[k0]], 0);
         }
      });
      for (int k : order) {
         poly = bridgeHole (poly, holes.get(k), right[k], holes);
         if (poly == null) {
            return null;
         }
      }
      return poly;
   }

   private ArrayList<Integer> bridgeHole (
      ArrayList<Integer> poly, int[] hole, int mi, ArrayList<int[]> holes) {

      int nh = hole.length;
      int M = hole[mi];
      int Mprev = hole[(mi-1+nh)%nh];
      int Mnext = hole[(mi+1)%nh];
      int n = poly.size();
      Integer[] cand = new Integer[n];
      final double[] dist = new double[n];
      Point2d pm = myPointXY[M];
      for (int j=0; j<n; j++) {
         cand[j] = j;
         dist[j] = pm.distance (myPointXY[poly.get(j)]);
      }
      java.util.Arrays.sort (cand, new Comparator<Integer>() {
         public int compare (Integer j0, Integer j1) {
            return Double.compare (dist[j0], dist[j1]);
         }
      });
      for (int j : cand) {
         int Q = poly.get(j);
         if (Q == M) {
            continue;
         }
         int Qprev = poly.get((j-1+n)%n);
         int Qnext = poly.get((j+1)%n);
         if (!locallyInside (Qprev, Q, Qnext, M) ||
             !locallyInside (Mprev, M, Mnext, Q)) {
            continue;
         }
         if (bridgeBlocked (M, Q, poly)) {
            continue;
         }
         boolean blocked = false;
         for (int[] h : holes) {
            ArrayList<Integer> hl = new ArrayList<>();
            for (int v : h) {
               hl.add (v);
            }
            if (bridgeBlocked (M, Q, hl)) {
               blocked = true;
               break;
            }
         }
         if (blocked) {
            continue;
         }
         ArrayList<Integer> merged = new ArrayList<>(n+nh+2);
         for (int i=0; i<=j; i++) {
            merged.add (poly.get(i));
         }
         for (int i=0; i<=nh; i++) {
            merged.add (hole[(mi+i)%nh]);
         }
         merged.add (Q);
         for (int i=j+1; i<n; i++) {
            merged.add (poly.get(i));
         }
         return merged;
      }
      return null;
   }

   /**
    * Returns {@code true} if the direction from v to w lies strictly
    * inside the interior angle at v of a polygon whose interior lies to the
    * left of (prev, v, next).
    */
   private boolean locallyInside (int prev, int v, int next, int w) {
      int convex = orientPoints (prev, v, next);
      int o1 = orientPoints (v, next, w);
      int o2 = orientPoints (prev, v, w);
      if (convex > 0) {
         return o1 > 0 && o2 > 0;
      }
      else {
         return o1 > 0 || o2 > 0;
      }
   }

   /**
    * Returns {@code true} if the segment (M,Q) meets any edge of a cycle,
    * other than by sharing an end point without overlapping.
    */
   private boolean bridgeBlocked (int M, int Q, ArrayList<Integer> cycle) {
      int n = cycle.size();
      for (int i=0; i<n; i++) {
         if (segmentMeetsEdge (M, Q, cycle.get(i), cycle.get((i+1)%n))) {
            return true;
         }
      }
      return false;
   }

   /**
    * Returns {@code true} if the segment (M,Q) meets the edge (u,v), other
    * than by sharing an end point without overlapping.
    */
   private boolean segmentMeetsEdge (int M, int Q, int u, int v) {
      {
         boolean us = (u == M || u == Q);
         boolean vs = (v == M || v == Q);
         if (us && vs) {
            // edge coincides with the segment, unless degenerate
            return u != v;
         }
         if (us || vs) {
            int sh = us ? u : v;
            int w = us ? v : u;
            int other = (sh == M ? Q : M);
            return (orientPoints (M, Q, w) == 0 &&
                    (onSegmentPoints (w, M, Q) ||
                     onSegmentPoints (other, sh, w)));
         }
         int o1 = orientPoints (M, Q, u);
         int o2 = orientPoints (M, Q, v);
         if (o1*o2 > 0) {
            return false;
         }
         int o3 = orientPoints (u, v, M);
         int o4 = orientPoints (u, v, Q);
         if (o3*o4 > 0) {
            return false;
         }
         if (o1 == 0 && o2 == 0) {
            return (onSegmentPoints (u, M, Q) || onSegmentPoints (v, M, Q) ||
                    onSegmentPoints (M, u, v) || onSegmentPoints (Q, u, v));
         }
         return true;
      }
   }

   /**
    * Triangulates a counterclockwise, weakly simple polygon by ear
    * clipping, using exact predicates. An ear must turn strictly left and
    * its closed triangle must contain no other polygon point (points
    * equal to its own corners are ignored, which allows for bridges).
    *
    * @return {@code false} if no ear could be found at some stage
    */
   private boolean earClip (ArrayList<Integer> poly, ArrayList<int[]> tris) {
      ArrayList<Integer> v = new ArrayList<>(poly);
      while (v.size() > 3) {
         int n = v.size();
         boolean clipped = false;
         for (int i=0; i<n && !clipped; i++) {
            int a = v.get((i-1+n)%n);
            int b = v.get(i);
            int c = v.get((i+1)%n);
            if (orientPoints (a, b, c) <= 0) {
               continue;
            }
            boolean ok = true;
            for (int j=0; j<n && ok; j++) {
               int w = v.get(j);
               if (w == a || w == b || w == c) {
                  continue;
               }
               if (orientPoints (a, b, w) >= 0 &&
                   orientPoints (b, c, w) >= 0 &&
                   orientPoints (c, a, w) >= 0) {
                  ok = false;
               }
            }
            if (ok) {
               tris.add (new int[] { a, b, c });
               v.remove (i);
               clipped = true;
            }
         }
         if (!clipped) {
            return false;
         }
      }
      if (orientPoints (v.get(0), v.get(1), v.get(2)) <= 0) {
         return false;
      }
      tris.add (new int[] { v.get(0), v.get(1), v.get(2) });
      return true;
   }

   // ------------------------------------------------------------------
   // Phase 5: visibility of cells
   // ------------------------------------------------------------------

   private static long dirEdgeKey (int u, int v) {
      return ((long)u << 32) | (v & 0xffffffffL);
   }

   /**
    * Returns the cell of face split fs that contains the directed triangle
    * edge (u,v), or -1 if there is none.
    */
   private int cellOfEdge (FaceSplit fs, int u, int v) {
      if (fs.edgeCells == null) {
         fs.edgeCells = new HashMap<>();
         for (int i=0; i<fs.tris.size(); i++) {
            int[] t = fs.tris.get(i);
            for (int k=0; k<3; k++) {
               fs.edgeCells.put (
                  dirEdgeKey (t[k], t[(k+1)%3]), fs.triCells.get(i));
            }
         }
      }
      Integer c = fs.edgeCells.get (dirEdgeKey (u, v));
      return c != null ? c : -1;
   }

   private int findCell (int[] parent, int i) {
      while (parent[i] != i) {
         parent[i] = parent[parent[i]];
         i = parent[i];
      }
      return i;
   }

   /**
    * Determines which cells are visible, i.e., not covered by any front
    * face above them, and are therefore part of the envelope. Calls {@link
    * #computeFaceSplits} first if necessary.
    *
    * <p>Visibility can change only across the projections of silhouette
    * edges, all of which are cell boundaries. Cells are therefore grouped
    * into components, by joining the cells on either side of each piece of
    * a front edge that is not a silhouette, and visibility is constant on
    * each component. It is evaluated once per component, at the incenter
    * of the component's triangle with the largest inradius, which lies at
    * least that far from every silhouette.
    */
   public void computeVisibility() {
      if (myFaceSplits == null) {
         computeFaceSplits();
      }
      int nf = myTris.length;
      int[] cellBase = new int[nf];
      int ncells = 0;
      for (int fi=0; fi<nf; fi++) {
         cellBase[fi] = ncells;
         FaceSplit fs = myFaceSplits[fi];
         if (fs != null && fs.error == null) {
            ncells += fs.numCells;
         }
      }
      int[] parent = new int[ncells];
      for (int i=0; i<ncells; i++) {
         parent[i] = i;
      }
      // Pieces of silhouette edges, as unordered point pairs. A piece of a
      // non-silhouette edge can coincide with one, when the silhouette's
      // projection overlaps the edge collinearly, and visibility may then
      // change across it.
      HashSet<Long> silPieces = new HashSet<>();
      for (int[] se : mySilhouette) {
         int[] pts = myEdgePoints[se[2]];
         for (int i=0; i<pts.length-1; i++) {
            silPieces.add (dirEdgeKey (
               Math.min(pts[i],pts[i+1]), Math.max(pts[i],pts[i+1])));
         }
      }
      // join cells across pieces of non-silhouette front edges, unless the
      // piece is also a silhouette piece
      for (int e=0; e<myNumEdges; e++) {
         int f0 = myEdgeFaces[2*e];
         int f1 = myEdgeFaces[2*e+1];
         if (f1 == -1 || myIsSilhouette[e] ||
             myFaceClass[f0] != FRONT || myFaceClass[f1] != FRONT) {
            continue;
         }
         FaceSplit fs0 = myFaceSplits[f0];
         FaceSplit fs1 = myFaceSplits[f1];
         if (fs0.error != null || fs1.error != null) {
            continue;
         }
         // the points of e run from end 0 to end 1, which is the direction
         // of e in f0
         int[] pts = myEdgePoints[e];
         for (int i=0; i<pts.length-1; i++) {
            if (silPieces.contains (dirEdgeKey (
                   Math.min(pts[i],pts[i+1]), Math.max(pts[i],pts[i+1])))) {
               continue;
            }
            int c0 = cellOfEdge (fs0, pts[i], pts[i+1]);
            int c1 = cellOfEdge (fs1, pts[i+1], pts[i]);
            if (c0 >= 0 && c1 >= 0) {
               int r0 = findCell (parent, cellBase[f0]+c0);
               int r1 = findCell (parent, cellBase[f1]+c1);
               if (r0 != r1) {
                  parent[r0] = r1;
               }
            }
         }
      }
      // number the components
      int[] compIdx = new int[ncells];
      Arrays.fill (compIdx, -1);
      int ncomps = 0;
      for (int i=0; i<ncells; i++) {
         int r = findCell (parent, i);
         if (compIdx[r] == -1) {
            compIdx[r] = ncomps++;
         }
         compIdx[i] = compIdx[r];
      }
      myNumComponents = ncomps;
      // find the probe triangle of each component
      double[] bestRadius = new double[ncomps];
      int[] bestFace = new int[ncomps];
      int[] bestTri = new int[ncomps];
      Arrays.fill (bestRadius, -1);
      for (int fi=0; fi<nf; fi++) {
         FaceSplit fs = myFaceSplits[fi];
         if (fs == null || fs.error != null) {
            continue;
         }
         fs.cellComponent = new int[fs.numCells];
         for (int c=0; c<fs.numCells; c++) {
            fs.cellComponent[c] = compIdx[cellBase[fi]+c];
         }
         for (int i=0; i<fs.tris.size(); i++) {
            int comp = fs.cellComponent[fs.triCells.get(i)];
            double r = inradius (fs.tris.get(i));
            if (r > bestRadius[comp]) {
               bestRadius[comp] = r;
               bestFace[comp] = fi;
               bestTri[comp] = i;
            }
         }
      }
      // evaluate visibility at each probe
      FaceGrid grid = new FaceGrid();
      boolean[] compVisible = new boolean[ncomps];
      myNumWeakProbes = 0;
      myMinProbeRadius = Double.POSITIVE_INFINITY;
      myProbeFaces = bestFace;
      myProbePoints = new Point2d[ncomps];
      for (int comp=0; comp<ncomps; comp++) {
         int[] t = myFaceSplits[bestFace[comp]].tris.get(bestTri[comp]);
         Point2d c = new Point2d();
         incenter (c, t);
         myProbePoints[comp] = c;
         compVisible[comp] = (coveringFace (bestFace[comp], c, grid) == -1);
         myMinProbeRadius = Math.min (myMinProbeRadius, bestRadius[comp]);
         if (bestRadius[comp] < WEAK_PROBE_FRAC*mySize) {
            myNumWeakProbes++;
         }
      }
      for (int fi=0; fi<nf; fi++) {
         FaceSplit fs = myFaceSplits[fi];
         if (fs == null || fs.error != null) {
            continue;
         }
         fs.cellVisible = new boolean[fs.numCells];
         for (int ci=0; ci<fs.numCells; ci++) {
            fs.cellVisible[ci] = compVisible[fs.cellComponent[ci]];
         }
      }
   }

   /**
    * Returns the number of visibility components found by {@link
    * #computeVisibility}.
    */
   public int numVisibilityComponents() {
      return myNumComponents;
   }

   /**
    * Returns the number of components whose probe triangle had an inradius
    * below a small fraction of the size of B, for which the visibility
    * test may be unreliable.
    */
   public int numWeakProbes() {
      return myNumWeakProbes;
   }

   /**
    * Returns the smallest probe inradius over all components.
    */
   public double getMinProbeRadius() {
      return myMinProbeRadius;
   }

   private double inradius (int[] t) {
      Point2d p0 = myPointXY[t[0]];
      Point2d p1 = myPointXY[t[1]];
      Point2d p2 = myPointXY[t[2]];
      double a2 = (p1.x-p0.x)*(p2.y-p0.y) - (p1.y-p0.y)*(p2.x-p0.x);
      double per = p0.distance(p1) + p1.distance(p2) + p2.distance(p0);
      return per > 0 ? Math.max (0, a2)/per : 0;
   }

   private void incenter (Point2d c, int[] t) {
      Point2d p0 = myPointXY[t[0]];
      Point2d p1 = myPointXY[t[1]];
      Point2d p2 = myPointXY[t[2]];
      double l0 = p1.distance (p2);
      double l1 = p2.distance (p0);
      double l2 = p0.distance (p1);
      double sum = l0 + l1 + l2;
      c.x = (l0*p0.x + l1*p1.x + l2*p2.x)/sum;
      c.y = (l0*p0.y + l1*p1.y + l2*p2.y)/sum;
   }

   /**
    * Grid of the front faces, by their projected bounding boxes.
    */
   private class FaceGrid {
      int[] faces;
      SegmentGrid grid;
      ArrayList<Integer> found = new ArrayList<>();

      FaceGrid() {
         ArrayList<Integer> flist = new ArrayList<>();
         for (int fi=0; fi<myTris.length; fi++) {
            if (myFaceClass[fi] == FRONT) {
               flist.add (fi);
            }
         }
         faces = new int[flist.size()];
         double[][] boxes = new double[faces.length][];
         for (int k=0; k<faces.length; k++) {
            faces[k] = flist.get(k);
            boxes[k] = faceBox (faces[k]);
         }
         grid = new SegmentGrid (boxes);
      }

      /**
       * Finds the front faces whose bounding boxes contain point c.
       */
      ArrayList<Integer> find (Point2d c) {
         grid.find (found, new double[] { c.x, c.y, c.x, c.y });
         for (int i=0; i<found.size(); i++) {
            found.set (i, faces[found.get(i)]);
         }
         return found;
      }
   }

   private double[] faceBox (int fi) {
      int[] tri = myTris[fi];
      double[] b = new double[] {
         Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
         Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
      for (int k=0; k<3; k++) {
         Point2d p = myXY[tri[k]];
         b[0] = Math.min (b[0], p.x); b[1] = Math.min (b[1], p.y);
         b[2] = Math.max (b[2], p.x); b[3] = Math.max (b[3], p.y);
      }
      return b;
   }

   /**
    * Computes the barycentric coordinates of point c with respect to the
    * projection of front face fi, and returns the height of the face above
    * c.
    */
   double heightOnFace (int fi, Point2d c, double[] lam) {
      int[] tri = myTris[fi];
      Point2d p0 = myXY[tri[0]];
      Point2d p1 = myXY[tri[1]];
      Point2d p2 = myXY[tri[2]];
      double det = (p1.x-p0.x)*(p2.y-p0.y) - (p1.y-p0.y)*(p2.x-p0.x);
      lam[1] = ((c.x-p0.x)*(p2.y-p0.y) - (c.y-p0.y)*(p2.x-p0.x))/det;
      lam[2] = ((p1.x-p0.x)*(c.y-p0.y) - (p1.y-p0.y)*(c.x-p0.x))/det;
      lam[0] = 1 - lam[1] - lam[2];
      return (lam[0]*myPnts[tri[0]].z + lam[1]*myPnts[tri[1]].z +
              lam[2]*myPnts[tri[2]].z);
   }

   /**
    * Returns the probe face of visibility component comp.
    */
   public int getProbeFace (int comp) {
      return myProbeFaces[comp];
   }

   /**
    * Returns the probe point of visibility component comp.
    */
   public Point2d getProbePoint (int comp) {
      return myProbePoints[comp];
   }

   /**
    * Returns a front face that covers point c, inside the projection of
    * front face fi, by lying above fi there, or -1 if there is none. Faces
    * at the same height (to within a tolerance) cover fi if their index is
    * lower, so that exactly one of a set of coincident faces is visible.
    */
   int coveringFace (int fi, Point2d c) {
      return coveringFace (fi, c, new FaceGrid());
   }

   private int coveringFace (int fi, Point2d c, FaceGrid grid) {
      double[] lam = new double[3];
      double zT = heightOnFace (fi, c, lam);
      double htol = HEIGHT_TOL_FRAC*mySize;
      for (int fj : grid.find (c)) {
         if (fj == fi) {
            continue;
         }
         double zF = heightOnFace (fj, c, lam);
         if (lam[0] < -INSIDE_TOL || lam[1] < -INSIDE_TOL ||
             lam[2] < -INSIDE_TOL) {
            continue;
         }
         if (zF > zT + htol || (zF >= zT - htol && fj < fi)) {
            return fj;
         }
      }
      return -1;
   }

   // ------------------------------------------------------------------
   // Phase 6: building the solid
   // ------------------------------------------------------------------

   // Output vertex keys. A floor vertex at overlay point p on front face T
   // is identified by where p lies on T: at a vertex of T (VKEY, by B
   // vertex), on a side of T (EKEY, by edge and point) or in its interior
   // (FKEY, by face and point). Adjacent faces therefore share the
   // vertices along their common edges. ZKEY vertices lie below p at zlow,
   // and SKEY vertices subdivide the wall column at p.
   private static final long VKEY = 1;
   private static final long EKEY = 2;
   private static final long FKEY = 3;
   private static final long ZKEY = 4;
   private static final long SKEY = 5;

   private static long vkey (long type, long a, long b) {
      return (type << 60) | (a << 30) | b;
   }

   private static long keyType (long key) {
      return key >>> 60;
   }

   private static int keyA (long key) {
      return (int)((key >>> 30) & 0x3fffffffL);
   }

   private static int keyB (long key) {
      return (int)(key & 0x3fffffffL);
   }

   /**
    * Sets the target maximum length of wall edges along the sweep
    * direction. A value {@code <= 0} means that the mean edge length of B
    * is used.
    */
   public void setMaxWallEdgeLength (double len) {
      myMaxWallEdgeLength = len;
   }

   /**
    * Returns the target maximum length of wall edges. See {@link
    * #setMaxWallEdgeLength}.
    */
   public double getMaxWallEdgeLength() {
      return myMaxWallEdgeLength;
   }

   /**
    * Sets the spacing of the grid of interior points added to the cap. A
    * value {@code <= 0} means that the wall edge length is used (see {@link
    * #setMaxWallEdgeLength}).
    */
   public void setCapSpacing (double h) {
      myCapSpacing = h;
   }

   /**
    * Returns the cap grid spacing. See {@link #setCapSpacing}.
    */
   public double getCapSpacing() {
      return myCapSpacing;
   }

   private double wallEdgeLength() {
      if (myMaxWallEdgeLength > 0) {
         return myMaxWallEdgeLength;
      }
      double sum = 0;
      for (int e=0; e<myNumEdges; e++) {
         sum += myPnts[myEdgeVtxs[2*e]].distance (myPnts[myEdgeVtxs[2*e+1]]);
      }
      return myNumEdges > 0 ? sum/myNumEdges : mySize;
   }

   /**
    * Returns the key of the floor vertex at overlay point p on front face
    * fi.
    */
   private long floorKey (int fi, int p) {
      int[] tri = myTris[fi];
      for (int k=0; k<3; k++) {
         if (myNodePoint[tri[k]] == p) {
            return vkey (VKEY, tri[k], 0);
         }
      }
      for (int k=0; k<3; k++) {
         int e = myFaceEdges[3*fi+k];
         for (int q : myEdgePoints[e]) {
            if (q == p) {
               return vkey (EKEY, e, p);
            }
         }
      }
      return vkey (FKEY, fi, p);
   }

   /**
    * Returns the z coordinate of a floor or cap vertex, given by its key,
    * at overlay point p.
    */
   private double keyZ (long key, int p, double zlow) {
      long type = keyType (key);
      if (type == VKEY) {
         return myPnts[keyA(key)].z;
      }
      else if (type == EKEY) {
         // interpolate along the edge
         int e = keyA (key);
         Point3d a = myPnts[myEdgeVtxs[2*e]];
         Point3d b = myPnts[myEdgeVtxs[2*e+1]];
         Point2d x = myPointXY[p];
         double dx = b.x-a.x, dy = b.y-a.y;
         double t = ((x.x-a.x)*dx + (x.y-a.y)*dy)/(dx*dx + dy*dy);
         t = Math.max (0, Math.min (1, t));
         return a.z + t*(b.z-a.z);
      }
      else if (type == FKEY) {
         return heightOnFace (keyA(key), myPointXY[p], new double[3]);
      }
      else if (type == ZKEY) {
         return zlow;
      }
      else {
         throw new IllegalArgumentException ("key type "+type+" has no z");
      }
   }

   /**
    * A visible cell on one side of a directed constraint edge (a piece of a
    * face boundary or a silhouette piece inside a face), with the B edge
    * that supports the piece, directed along it.
    */
   private static class SideInfo {
      int face;
      int sa, sb;

      SideInfo (int face, int sa, int sb) {
         this.face = face;
         this.sa = sa;
         this.sb = sb;
      }
   }

   /**
    * A wall panel between overlay points a and b, whose outward side lies
    * to the right of a->b. Its top and bottom edges are given by vertex
    * keys at a and b.
    */
   private static class Panel {
      int a, b;
      long topA, topB, botA, botB;
      boolean rim; // descends to zlow, below a rim edge
   }

   /**
    * An edge of the rim, where the solid's upper surface meets a wall that
    * descends to zlow. The footprint of the solid lies to the left of a->b.
    */
   private static class RimEdge {
      int a, b;
      long topA, topB;
      // bound on the distance of the edge from the original rim
      double dev;
      boolean dead;
      // edge lies on the boundary of the excluded faces; never filled
      boolean fixed;
   }

   /**
    * Vertex column at an overlay point: the keys of the vertices at that
    * point, sorted by z, including axial subdivision vertices.
    */
   private static class Column {
      HashMap<Long,Double> levels = new HashMap<>();
      long[] keys;
      double[] zs;
      HashMap<Long,Integer> index = new HashMap<>();
   }

   /**
    * Builds the swept solid: the visible cells form its upper surface,
    * walls descend from each discontinuity of the envelope to the surface
    * below it or to z = zlow, and, if {@code closed} is true, a cap closes
    * the solid at zlow. Otherwise the solid is left open at zlow. The mesh
    * is in world coordinates if this EnvelopeSweep was created from a mesh
    * and direction, and in frame F otherwise.
    *
    * @param zlow level in frame F at which the solid is truncated. Must be
    * below all of B.
    * @param closed if {@code true}, the solid is closed by a cap at zlow
    * @return the swept solid
    */
   public PolygonalMesh createSolid (double zlow, boolean closed) {
      if (myFaceSplits == null || myFaceSplits.length == 0 ||
          myNumComponents == 0) {
         computeVisibility();
      }
      for (Point3d p : myPnts) {
         if (p.z <= zlow) {
            throw new IllegalArgumentException (
               "zlow="+zlow+" is not below mesh B");
         }
      }
      myNumOverlapErrors = 0;
      myNumWalls = 0;
      myNumZeroWalls = 0;
      myNumCapFailures = 0;

      // visible cells on the left of each directed constraint edge
      HashMap<Long,SideInfo> sides = new HashMap<>();
      ArrayList<long[]> floorTris = new ArrayList<>();
      ArrayList<int[]> floorTriPnts = new ArrayList<>();
      for (int fi=0; fi<myTris.length; fi++) {
         FaceSplit fs = myFaceSplits[fi];
         if (fs == null || fs.error != null) {
            continue;
         }
         // constraint edges of this face, directed with the face's cells
         // on their left, with their supporting B edges
         HashMap<Long,int[]> constraints = new HashMap<>();
         int[] tri = myTris[fi];
         int nb = fs.boundary.length;
         int side = 0;
         for (int i=0; i<nb; i++) {
            int u = fs.boundary[i];
            int v = fs.boundary[(i+1)%nb];
            // advance to the side of T that contains piece (u,v)
            while (side < 2 &&
                   myNodePoint[tri[(side+1)%3]] == u) {
               side++;
            }
            constraints.put (dirEdgeKey (u, v),
                             new int[] { tri[side], tri[(side+1)%3] });
         }
         for (int[] ie : fs.innerEdges) {
            int s = ie[2];
            int s0 = myEdgeVtxs[2*s];
            int s1 = myEdgeVtxs[2*s+1];
            // the points of s run from s0 to s1, so if p comes before q,
            // (p,q) runs along s0->s1
            int pi = indexOf (myEdgePoints[s], ie[0]);
            int qi = indexOf (myEdgePoints[s], ie[1]);
            if (pi < qi) {
               constraints.put (dirEdgeKey (ie[0], ie[1]), new int[] {s0, s1});
               constraints.put (dirEdgeKey (ie[1], ie[0]), new int[] {s1, s0});
            }
            else {
               constraints.put (dirEdgeKey (ie[0], ie[1]), new int[] {s1, s0});
               constraints.put (dirEdgeKey (ie[1], ie[0]), new int[] {s0, s1});
            }
         }
         for (int i=0; i<fs.tris.size(); i++) {
            if (!fs.cellVisible[fs.triCells.get(i)]) {
               continue;
            }
            int[] t = fs.tris.get(i);
            floorTris.add (new long[] {
               floorKey (fi, t[0]), floorKey (fi, t[1]), floorKey (fi, t[2]) });
            floorTriPnts.add (t);
            for (int k=0; k<3; k++) {
               long ekey = dirEdgeKey (t[k], t[(k+1)%3]);
               int[] sup = constraints.get (ekey);
               if (sup != null) {
                  if (sides.put (ekey, new SideInfo (fi, sup[0], sup[1]))
                      != null) {
                     myNumOverlapErrors++;
                  }
               }
            }
         }
      }

      // B edges of excluded faces, by undirected key
      HashSet<Long> exclEdges = new HashSet<>();
      if (myExcluded != null) {
         for (int fi=0; fi<myTris.length; fi++) {
            if (myExcluded[fi]) {
               int[] tri = myTris[fi];
               for (int k=0; k<3; k++) {
                  exclEdges.add (undirectedKey (tri[k], tri[(k+1)%3]));
               }
            }
         }
      }

      // wall panels
      ArrayList<RimEdge> rims = new ArrayList<>();
      ArrayList<Panel> panels = new ArrayList<>();
      ArrayList<int[]> rimEdges = new ArrayList<>(); // {a, b, sa, sb}
      HashMap<Integer,Column> columns = new HashMap<>();
      for (Long ekey : sides.keySet()) {
         int p = (int)(ekey >> 32);
         int q = (int)(long)ekey;
         SideInfo L = sides.get (ekey);
         SideInfo R = sides.get (dirEdgeKey (q, p));
         if (R != null && p > q) {
            continue; // processed from the other side
         }
         Panel panel = new Panel();
         if (R == null) {
            // rim panels are created after notch filling
            RimEdge re = new RimEdge();
            re.a = p;
            re.b = q;
            re.topA = floorKey (L.face, p);
            re.topB = floorKey (L.face, q);
            re.fixed = exclEdges.contains (undirectedKey (L.sa, L.sb));
            rims.add (re);
            continue;
         }
         else {
            long lp = floorKey (L.face, p);
            long lq = floorKey (L.face, q);
            long rp = floorKey (R.face, p);
            long rq = floorKey (R.face, q);
            if (lp == rp && lq == rq) {
               continue; // the envelope is continuous here
            }
            double dz = (keyZ (lp, p, zlow) - keyZ (rp, p, zlow) +
                         keyZ (lq, q, zlow) - keyZ (rq, q, zlow));
            if (dz >= 0) {
               // L is on top; outward is to the right of p->q
               panel.a = p; panel.b = q;
               panel.topA = lp; panel.topB = lq;
               panel.botA = rp; panel.botB = rq;
            }
            else {
               panel.a = q; panel.b = p;
               panel.topA = rq; panel.topB = rp;
               panel.botA = lq; panel.botB = lp;
            }
            if (dz == 0) {
               myNumZeroWalls++;
            }
         }
         panels.add (panel);
      }
      myNumNotchFills = 0;
      if (myNotchWidth > 0) {
         myNumNotchFills =
            fillRimNotches (rims, floorTris, floorTriPnts, myNotchWidth);
      }
      for (RimEdge re : rims) {
         if (re.dead) {
            continue;
         }
         Panel panel = new Panel();
         panel.a = re.a;
         panel.b = re.b;
         panel.topA = re.topA;
         panel.topB = re.topB;
         panel.botA = vkey (ZKEY, re.a, 0);
         panel.botB = vkey (ZKEY, re.b, 0);
         panel.rim = true;
         panels.add (panel);
      }
      // collinear runs of panels are built as single planar walls; only
      // their end points get columns
      myNumPanelRuns = 0;
      myNumPanelRunFailures = 0;
      ArrayList<Panel> singles = new ArrayList<>();
      ArrayList<ArrayList<Panel>> longRuns = new ArrayList<>();
      for (ArrayList<Panel> run : findPanelRuns (panels)) {
         Panel p0 = run.get(0);
         Panel p1 = run.get(run.size()-1);
         addLevel (columns, p0.a, p0.topA, zlow);
         addLevel (columns, p0.a, p0.botA, zlow);
         addLevel (columns, p1.b, p1.topB, zlow);
         addLevel (columns, p1.b, p1.botB, zlow);
         if (run.size() > 1) {
            longRuns.add (run);
         }
         else {
            singles.add (p0);
            if (p0.rim) {
               rimEdges.add (new int[] { p0.a, p0.b, -1, -1 });
            }
         }
      }
      myNumWalls = singles.size() + longRuns.size();
      double wallLen = wallEdgeLength();
      for (Integer c : columns.keySet()) {
         buildColumn (c, columns.get(c), wallLen);
      }

      // assemble the mesh
      PolygonalMesh mesh = new PolygonalMesh();
      HashMap<Long,Vertex3d> vtxMap = new HashMap<>();
      for (int i=0; i<floorTris.size(); i++) {
         long[] keys = floorTris.get(i);
         int[] pts = floorTriPnts.get(i);
         Vertex3d v0 = getVertex (mesh, vtxMap, keys[0], pts[0], zlow, columns);
         Vertex3d v1 = getVertex (mesh, vtxMap, keys[1], pts[1], zlow, columns);
         Vertex3d v2 = getVertex (mesh, vtxMap, keys[2], pts[2], zlow, columns);
         mesh.addFace (v0, v1, v2);
      }
      for (Panel panel : singles) {
         addPanel (mesh, vtxMap, panel, columns, zlow);
      }
      for (ArrayList<Panel> run : longRuns) {
         boolean rim = run.get(0).rim;
         if (addPanelRun (mesh, vtxMap, run, columns, zlow)) {
            myNumPanelRuns++;
            if (rim) {
               rimEdges.add (new int[] {
                     run.get(0).a, run.get(run.size()-1).b, -1, -1 });
            }
         }
         else {
            // fall back to a panel for each edge, giving the interior
            // points columns without subdivision
            myNumPanelRunFailures++;
            for (int k=1; k<run.size(); k++) {
               Panel panel = run.get(k);
               addLevel (columns, panel.a, panel.topA, zlow);
               addLevel (columns, panel.a, panel.botA, zlow);
               buildColumn (
                  panel.a, columns.get(panel.a), Double.POSITIVE_INFINITY);
            }
            for (Panel panel : run) {
               addPanel (mesh, vtxMap, panel, columns, zlow);
               if (rim) {
                  rimEdges.add (new int[] { panel.a, panel.b, -1, -1 });
               }
            }
         }
      }
      if (closed) {
         addCap (mesh, vtxMap, rimEdges, columns, zlow);
      }
      if (myR != null) {
         mesh.transform (new maspack.matrix.RigidTransform3d (
            new Vector3d(), myR));
      }
      return mesh;
   }

   /**
    * Fills narrow notches in the rim. A notch is a point b at which the rim
    * turns right by at least {@link #MIN_NOTCH_TURN}, with one incoming
    * rim edge (a,b) and one outgoing edge (b,c), and at which the upper
    * surface is continuous. It is filled by adding the floor triangle
    * (a,c,b) and replacing the two edges by (a,c), provided that the
    * triangle is clear of the rest of the rim, and that it lies within
    * distance {@code width} of the original rim. Rim edges on the boundary
    * of excluded faces are never filled, since they are artificial and
    * filling them could change the envelope elsewhere. As in
    * RecessBuilder's filling of patch notches, an upper bound on each rim
    * edge's distance from the original rim is maintained, so that repeated
    * filling cannot erode smooth concave boundaries. Filling adds only to
    * the solid, and removes sharp rim turns that would otherwise produce
    * inverted faces when the solid is offset.
    *
    * @return number of notches filled
    */
   private int fillRimNotches (
      ArrayList<RimEdge> rims, ArrayList<long[]> floorTris,
      ArrayList<int[]> floorTriPnts, double width) {

      HashMap<Integer,ArrayList<RimEdge>> outs = new HashMap<>();
      HashMap<Integer,ArrayList<RimEdge>> ins = new HashMap<>();
      for (RimEdge re : rims) {
         addToMap (outs, re.a, re);
         addToMap (ins, re.b, re);
      }
      int nfills = 0;
      boolean filled = true;
      while (filled) {
         filled = false;
         int nrims = rims.size();
         for (int k=0; k<nrims; k++) {
            RimEdge e1 = rims.get(k);
            if (e1.dead) {
               continue;
            }
            int b = e1.b;
            ArrayList<RimEdge> bouts = outs.get (b);
            ArrayList<RimEdge> bins = ins.get (b);
            if (bouts == null || bouts.size() != 1 || bins.size() != 1) {
               continue;
            }
            RimEdge e2 = bouts.get(0);
            int a = e1.a;
            int c = e2.b;
            if (a == c || e1.topB != e2.topA || e1.fixed || e2.fixed) {
               continue;
            }
            // the loop must have more than three edges
            ArrayList<RimEdge> couts = outs.get (c);
            boolean small = false;
            if (couts != null) {
               for (RimEdge e3 : couts) {
                  if (e3.b == a) {
                     small = true;
                  }
               }
            }
            if (small || orientPoints (a, b, c) >= 0) {
               continue;
            }
            Point2d pa = myPointXY[a];
            Point2d pb = myPointXY[b];
            Point2d pc = myPointXY[c];
            if (turnAngle (pa, pb, pc) < MIN_NOTCH_TURN) {
               continue;
            }
            double newDev =
               notchWidth (pa, pb, pc) + Math.max (e1.dev, e2.dev);
            if (newDev > width) {
               continue;
            }
            if (!earIsClear (a, b, c, rims)) {
               continue;
            }
            floorTris.add (new long[] { e1.topA, e2.topB, e1.topB });
            floorTriPnts.add (new int[] { a, c, b });
            e1.dead = true;
            e2.dead = true;
            outs.get(a).remove (e1);
            ins.get(b).remove (e1);
            outs.get(b).remove (e2);
            ins.get(c).remove (e2);
            RimEdge re = new RimEdge();
            re.a = a;
            re.b = c;
            re.topA = e1.topA;
            re.topB = e2.topB;
            re.dev = newDev;
            rims.add (re);
            addToMap (outs, a, re);
            addToMap (ins, c, re);
            nfills++;
            filled = true;
         }
      }
      return nfills;
   }

   private static long undirectedKey (int i, int j) {
      return i < j ? (((long)i) << 32) | j : (((long)j) << 32) | i;
   }

   private static <T> void addToMap (
      HashMap<Integer,ArrayList<T>> map, int p, T re) {
      ArrayList<T> list = map.get (p);
      if (list == null) {
         list = new ArrayList<>();
         map.put (p, list);
      }
      list.add (re);
   }

   /**
    * Returns {@code true} if the ear triangle (a,c,b) of a rim notch at b
    * is clear of the rest of the rim: no other rim point lies in its
    * closed triangle, and no other rim edge meets the chord (a,c). Since
    * the footprint is bounded by the rim, the ear then lies outside it.
    */
   private boolean earIsClear (int a, int b, int c, ArrayList<RimEdge> rims) {
      for (RimEdge re : rims) {
         if (re.dead) {
            continue;
         }
         if ((re.a == a && re.b == b) || (re.a == b && re.b == c)) {
            continue;
         }
         for (int w : new int[] { re.a, re.b }) {
            if (w != a && w != b && w != c &&
                orientPoints (a, c, w) >= 0 &&
                orientPoints (c, b, w) >= 0 &&
                orientPoints (b, a, w) >= 0) {
               return false;
            }
         }
         if (segmentMeetsEdge (a, c, re.a, re.b)) {
            return false;
         }
      }
      return true;
   }

   /**
    * Returns the magnitude of the turn, in radians, from the direction of
    * (a,b) to that of (b,c).
    */
   private static double turnAngle (Point2d a, Point2d b, Point2d c) {
      double ux = b.x-a.x, uy = b.y-a.y;
      double vx = c.x-b.x, vy = c.y-b.y;
      return Math.abs (Math.atan2 (ux*vy-uy*vx, ux*vx+uy*vy));
   }

   /**
    * For an ear (a,b,c), returns the maximum, over the ear, of the distance
    * to the nearer of the edges (a,b) and (b,c). The maximum lies on the
    * chord (a,c), where it meets the bisector of the angle at b.
    */
   private static double notchWidth (Point2d a, Point2d b, Point2d c) {
      double lu = a.distance (b);
      double lv = c.distance (b);
      if (lu == 0 || lv == 0) {
         return 0;
      }
      double s = lu/(lu+lv);
      double mx = a.x + s*(c.x-a.x);
      double my = a.y + s*(c.y-a.y);
      return Math.min (segmentDistance (mx, my, b, a),
                       segmentDistance (mx, my, b, c));
   }

   private static double segmentDistance (
      double x, double y, Point2d p0, Point2d p1) {
      double dx = p1.x-p0.x, dy = p1.y-p0.y;
      double len2 = dx*dx + dy*dy;
      double t = (len2 == 0 ? 0 : ((x-p0.x)*dx + (y-p0.y)*dy)/len2);
      t = Math.max (0, Math.min (1, t));
      return Math.hypot (x-(p0.x+t*dx), y-(p0.y+t*dy));
   }

   /**
    * Sets the maximum width of rim notches that are filled by {@link
    * #createSolid}. A value {@code <= 0} (the default) disables filling.
    * See {@link #fillRimNotches} for details.
    */
   public void setNotchWidth (double w) {
      myNotchWidth = w;
   }

   /**
    * Returns the maximum width of rim notches that are filled. See {@link
    * #setNotchWidth}.
    */
   public double getNotchWidth() {
      return myNotchWidth;
   }

   /**
    * Returns the number of rim notches filled by the last call to {@link
    * #createSolid}.
    */
   public int numNotchFills() {
      return myNumNotchFills;
   }

   private static int indexOf (int[] arr, int x) {
      for (int i=0; i<arr.length; i++) {
         if (arr[i] == x) {
            return i;
         }
      }
      return -1;
   }

   private void addLevel (
      HashMap<Integer,Column> columns, int p, long key, double zlow) {
      Column col = columns.get (p);
      if (col == null) {
         col = new Column();
         columns.put (p, col);
      }
      if (!col.levels.containsKey (key)) {
         col.levels.put (key, keyZ (key, p, zlow));
      }
   }

   /**
    * Sorts the levels of the column at point p by z (and then by key), and
    * inserts subdivision vertices so that no gap between consecutive
    * vertices exceeds len.
    */
   private void buildColumn (int p, Column col, double len) {
      int n = col.levels.size();
      final long[] keys = new long[n];
      int i = 0;
      for (long key : col.levels.keySet()) {
         keys[i++] = key;
      }
      final HashMap<Long,Double> lev = col.levels;
      Long[] sorted = new Long[n];
      for (i=0; i<n; i++) {
         sorted[i] = keys[i];
      }
      java.util.Arrays.sort (sorted, new Comparator<Long>() {
         public int compare (Long k0, Long k1) {
            int c = Double.compare (lev.get(k0), lev.get(k1));
            return c != 0 ? c : Long.compare (k0, k1);
         }
      });
      ArrayList<Long> klist = new ArrayList<>();
      ArrayList<Double> zlist = new ArrayList<>();
      int nsub = 0;
      for (i=0; i<n; i++) {
         double z = lev.get (sorted[i]);
         if (i > 0) {
            double z0 = zlist.get (zlist.size()-1);
            int nseg = (int)Math.ceil ((z-z0)/len);
            for (int k=1; k<nseg; k++) {
               klist.add (vkey (SKEY, p, nsub++));
               zlist.add (z0 + (z-z0)*k/nseg);
            }
         }
         klist.add (sorted[i]);
         zlist.add (z);
      }
      col.keys = new long[klist.size()];
      col.zs = new double[klist.size()];
      for (i=0; i<col.keys.length; i++) {
         col.keys[i] = klist.get(i);
         col.zs[i] = zlist.get(i);
         col.index.put (col.keys[i], i);
      }
   }

   private Vertex3d getVertex (
      PolygonalMesh mesh, HashMap<Long,Vertex3d> vtxMap, long key, int p,
      double zlow, HashMap<Integer,Column> columns) {
      Vertex3d v = vtxMap.get (key);
      if (v == null) {
         double z;
         if (keyType (key) == SKEY) {
            Column col = columns.get (p);
            z = col.zs[col.index.get(key)];
         }
         else {
            z = keyZ (key, p, zlow);
         }
         Point2d xy = (keyType(key) == VKEY ? myXY[keyA(key)] : myPointXY[p]);
         v = mesh.addVertex (new Point3d (xy.x, xy.y, z));
         vtxMap.put (key, v);
      }
      return v;
   }

   /**
    * Adds the triangles of a wall panel, joining the column vertices at a
    * and b between the panel's bottom and top keys. Seen from outside (to
    * the right of a->b), a is on the left, and the triangles are
    * counterclockwise.
    */
   private void addPanel (
      PolygonalMesh mesh, HashMap<Long,Vertex3d> vtxMap, Panel panel,
      HashMap<Integer,Column> columns, double zlow) {

      Column ca = columns.get (panel.a);
      Column cb = columns.get (panel.b);
      int a0 = ca.index.get (panel.botA), a1 = ca.index.get (panel.topA);
      int b0 = cb.index.get (panel.botB), b1 = cb.index.get (panel.topB);
      if (a0 > a1) { int t = a0; a0 = a1; a1 = t; }
      if (b0 > b1) { int t = b0; b0 = b1; b1 = t; }
      double za0 = ca.zs[a0], za1 = ca.zs[a1];
      double zb0 = cb.zs[b0], zb1 = cb.zs[b1];
      int i = a0, j = b0;
      while (i < a1 || j < b1) {
         boolean advanceA;
         if (i == a1) {
            advanceA = false;
         }
         else if (j == b1) {
            advanceA = true;
         }
         else {
            double ha = (za1 > za0 ?
               (ca.zs[i+1]-za0)/(za1-za0) : (i+1-a0)/(double)(a1-a0));
            double hb = (zb1 > zb0 ?
               (cb.zs[j+1]-zb0)/(zb1-zb0) : (j+1-b0)/(double)(b1-b0));
            advanceA = (ha <= hb);
         }
         Vertex3d va = getVertex (
            mesh, vtxMap, ca.keys[i], panel.a, zlow, columns);
         Vertex3d vb = getVertex (
            mesh, vtxMap, cb.keys[j], panel.b, zlow, columns);
         if (advanceA) {
            Vertex3d vn = getVertex (
               mesh, vtxMap, ca.keys[i+1], panel.a, zlow, columns);
            mesh.addFace (va, vb, vn);
            i++;
         }
         else {
            Vertex3d vn = getVertex (
               mesh, vtxMap, cb.keys[j+1], panel.b, zlow, columns);
            mesh.addFace (va, vb, vn);
            j++;
         }
      }
   }

   /**
    * Groups wall panels into runs. A run passes through a point at which
    * exactly one panel ends and one begins, both of the same kind (rim or
    * step), with continuous top and bottom keys and nonzero height,
    * provided that the run's points stay collinear in xy and advance along
    * it. The wall of a run is then planar, and is built as a single
    * polygon, so that the many points produced where B edges are nearly
    * parallel to the sweep direction do not each get a subdivided column.
    */
   private ArrayList<ArrayList<Panel>> findPanelRuns (ArrayList<Panel> panels) {
      HashMap<Integer,ArrayList<Panel>> outs = new HashMap<>();
      HashMap<Integer,ArrayList<Panel>> ins = new HashMap<>();
      for (Panel pnl : panels) {
         addToMap (outs, pnl.a, pnl);
         addToMap (ins, pnl.b, pnl);
      }
      // points through which a run may pass
      HashSet<Integer> pass = new HashSet<>();
      for (Integer p : outs.keySet()) {
         ArrayList<Panel> o = outs.get (p);
         ArrayList<Panel> i = ins.get (p);
         if (o.size() == 1 && i != null && i.size() == 1) {
            Panel po = o.get(0);
            Panel pi = i.get(0);
            if (po.rim == pi.rim && pi.topB == po.topA &&
                pi.botB == po.botA && po.topA != po.botA) {
               pass.add (p);
            }
         }
      }
      ArrayList<ArrayList<Panel>> runs = new ArrayList<>();
      HashSet<Panel> visited = new HashSet<>();
      // start at panels whose first point is not a pass point, then at the
      // remaining panels, which form closed chains of pass points
      for (int sweep=0; sweep<2; sweep++) {
         for (Panel e0 : panels) {
            if (visited.contains (e0) ||
                (sweep == 0 && pass.contains (e0.a))) {
               continue;
            }
            ArrayList<Panel> run = new ArrayList<>();
            Panel e = e0;
            while (true) {
               visited.add (e);
               run.add (e);
               if (!pass.contains (e.b)) {
                  break;
               }
               Panel next = outs.get (e.b).get(0);
               if (visited.contains (next)) {
                  break;
               }
               if (!runIsStraight (run, next.b)) {
                  runs.add (run);
                  run = new ArrayList<>();
               }
               e = next;
            }
            runs.add (run);
         }
      }
      return runs;
   }

   /**
    * Checks whether the points of run, extended to point q, are collinear
    * in xy and advance strictly from the run's first point to q.
    */
   private boolean runIsStraight (ArrayList<Panel> run, int q) {
      Point2d p0 = myPointXY[run.get(0).a];
      Point2d p1 = myPointXY[q];
      double dx = p1.x-p0.x, dy = p1.y-p0.y;
      double len = Math.sqrt (dx*dx + dy*dy);
      if (len == 0) {
         return false;
      }
      dx /= len;
      dy /= len;
      double sprev = 0;
      for (int k=0; k<run.size(); k++) {
         Point2d x = myPointXY[run.get(k).b];
         double ex = x.x-p0.x, ey = x.y-p0.y;
         if (Math.abs (ex*dy - ey*dx) > RUN_COLLINEAR_TOL*len) {
            return false;
         }
         double sk = ex*dx + ey*dy;
         if (sk <= sprev) {
            return false;
         }
         sprev = sk;
      }
      return sprev < len;
   }

   /**
    * Adds the wall of a run of collinear panels as a single planar
    * polygon, triangulated in the wall's plane: the end columns, the top
    * keys along the run, and the bottom keys along it, which are omitted
    * for a rim run since they lie on the straight bottom edge at zlow.
    *
    * @return false if the polygon could not be triangulated, in which case
    * nothing is added
    */
   private boolean addPanelRun (
      PolygonalMesh mesh, HashMap<Long,Vertex3d> vtxMap,
      ArrayList<Panel> run, HashMap<Integer,Column> columns, double zlow) {

      int n = run.size();
      Panel r0 = run.get(0);
      Panel r1 = run.get(n-1);
      int pa = r0.a;
      int pb = r1.b;
      Column ca = columns.get (pa);
      Column cb = columns.get (pb);
      int a0 = ca.index.get (r0.botA), a1 = ca.index.get (r0.topA);
      int b0 = cb.index.get (r1.botB), b1 = cb.index.get (r1.topB);
      if (a0 > a1 || b0 > b1) {
         return false;
      }
      Point2d p0 = myPointXY[pa];
      Point2d p1 = myPointXY[pb];
      double len = p0.distance (p1);
      double dx = (p1.x-p0.x)/len, dy = (p1.y-p0.y)/len;
      double[] s = new double[n]; // s of the interior points
      for (int k=1; k<n; k++) {
         Point2d x = myPointXY[run.get(k).a];
         s[k] = (x.x-p0.x)*dx + (x.y-p0.y)*dy;
      }
      // polygon, counterclockwise seen from outside (right of the run):
      // up the far column, back along the top, down the near column, and
      // forward along the bottom
      ArrayList<Long> keys = new ArrayList<>();
      ArrayList<Integer> pnts = new ArrayList<>();
      ArrayList<double[]> sz = new ArrayList<>();
      for (int j=b0; j<=b1; j++) {
         keys.add (cb.keys[j]);
         pnts.add (pb);
         sz.add (new double[] { len, cb.zs[j] });
      }
      for (int k=n-1; k>=1; k--) {
         Panel pnl = run.get(k);
         keys.add (pnl.topA);
         pnts.add (pnl.a);
         sz.add (new double[] { s[k], keyZ (pnl.topA, pnl.a, zlow) });
      }
      for (int i=a1; i>=a0; i--) {
         keys.add (ca.keys[i]);
         pnts.add (pa);
         sz.add (new double[] { 0, ca.zs[i] });
      }
      if (!r0.rim) {
         for (int k=1; k<n; k++) {
            Panel pnl = run.get(k);
            keys.add (pnl.botA);
            pnts.add (pnl.a);
            sz.add (new double[] { s[k], keyZ (pnl.botA, pnl.a, zlow) });
         }
      }
      ArrayList<int[]> tris = new ArrayList<>();
      if (!earClipPlanar (sz, tris)) {
         return false;
      }
      Vertex3d[] vtxs = new Vertex3d[keys.size()];
      for (int k=0; k<vtxs.length; k++) {
         vtxs[k] = getVertex (
            mesh, vtxMap, keys.get(k), pnts.get(k), zlow, columns);
      }
      for (int[] t : tris) {
         mesh.addFace (vtxs[t[0]], vtxs[t[1]], vtxs[t[2]]);
      }
      return true;
   }

   /**
    * Triangulates a simple counterclockwise polygon in the plane by ear
    * clipping, choosing at each step the ear of best shape (largest area
    * relative to its longest edge squared). Points lying on a candidate
    * ear's boundary block it, so collinear runs of points are handled.
    *
    * @return false if no ear could be found
    */
   private static boolean earClipPlanar (
      ArrayList<double[]> pts, ArrayList<int[]> tris) {

      ArrayList<Integer> poly = new ArrayList<>();
      double smin = Double.POSITIVE_INFINITY, smax = -smin;
      double zmin = smin, zmax = -smin;
      for (int i=0; i<pts.size(); i++) {
         poly.add (i);
         double[] p = pts.get(i);
         smin = Math.min (smin, p[0]); smax = Math.max (smax, p[0]);
         zmin = Math.min (zmin, p[1]); zmax = Math.max (zmax, p[1]);
      }
      double ds = smax-smin, dz = zmax-zmin;
      double tol = 1e-12*(ds*ds + dz*dz);
      while (poly.size() >= 3) {
         int m = poly.size();
         int best = -1;
         double bestq = -1;
         for (int i=0; i<m; i++) {
            int ia = poly.get((i+m-1)%m), ib = poly.get(i);
            int ic = poly.get((i+1)%m);
            double[] a = pts.get(ia), b = pts.get(ib), c = pts.get(ic);
            double area2 = orient2 (a, b, c);
            if (area2 <= tol) {
               continue;
            }
            boolean clear = true;
            for (int j=0; j<m && clear; j++) {
               int iv = poly.get(j);
               if (iv == ia || iv == ib || iv == ic) {
                  continue;
               }
               double[] v = pts.get(iv);
               if (orient2 (a, b, v) >= -tol && orient2 (b, c, v) >= -tol &&
                   orient2 (c, a, v) >= -tol) {
                  clear = false;
               }
            }
            if (!clear) {
               continue;
            }
            double lmax = Math.max (dist2 (a, b),
                                    Math.max (dist2 (b, c), dist2 (c, a)));
            double q = area2/lmax;
            if (q > bestq) {
               bestq = q;
               best = i;
            }
         }
         if (best == -1) {
            return false;
         }
         tris.add (new int[] {
               poly.get((best+m-1)%m), poly.get(best), poly.get((best+1)%m) });
         poly.remove (best);
         if (m == 3) {
            break;
         }
      }
      return true;
   }

   private static double orient2 (double[] a, double[] b, double[] c) {
      return (b[0]-a[0])*(c[1]-a[1]) - (b[1]-a[1])*(c[0]-a[0]);
   }

   private static double dist2 (double[] a, double[] b) {
      double dx = b[0]-a[0], dy = b[1]-a[1];
      return dx*dx + dy*dy;
   }

   /**
    * Returns the number of panel runs (chains of collinear wall panels)
    * whose walls were built as single polygons by the last call to {@link
    * #createSolid}.
    */
   public int numPanelRuns() {
      return myNumPanelRuns;
   }

   /**
    * Returns the number of panel runs that could not be triangulated as
    * single polygons by the last call to {@link #createSolid}, and were
    * built panel by panel instead.
    */
   public int numPanelRunFailures() {
      return myNumPanelRunFailures;
   }

   /**
    * Adds a cap at zlow, bounded by the rim edges. Each rim edge {a, b, sa,
    * sb} has the solid's footprint on its left, and the B edge (sa, sb)
    * supports it. The rim is traced into loops, which are triangulated
    * with holes in the xy plane, and the triangles are added facing -z.
    */
   private void addCap (
      PolygonalMesh mesh, HashMap<Long,Vertex3d> vtxMap,
      ArrayList<int[]> rimEdges, HashMap<Integer,Column> columns,
      double zlow) {

      // trace loops: at each point, leave by the outgoing rim edge that is
      // first clockwise from the reverse of the incoming one, which keeps
      // the footprint on the left
      HalfEdgeList he = new HalfEdgeList();
      for (int[] re : rimEdges) {
         // only even half-edges are used
         he.add (re[0], re[1], re[2], re[3], false);
      }
      int nrim = rimEdges.size();
      HashMap<Integer,ArrayList<Integer>> outgoing = new HashMap<>();
      for (int k=0; k<nrim; k++) {
         int h = 2*k;
         ArrayList<Integer> list = outgoing.get (he.from.get(h));
         if (list == null) {
            list = new ArrayList<>();
            outgoing.put (he.from.get(h), list);
         }
         list.add (h);
      }
      boolean[] used = new boolean[nrim];
      ArrayList<int[]> outers = new ArrayList<>();
      ArrayList<int[]> holes = new ArrayList<>();
      for (int k0=0; k0<nrim; k0++) {
         if (used[k0]) {
            continue;
         }
         ArrayList<Integer> loop = new ArrayList<>();
         int h = 2*k0;
         int count = 0;
         boolean failed = false;
         while (!used[h/2]) {
            used[h/2] = true;
            loop.add (he.from.get(h));
            int v = he.to.get(h);
            ArrayList<Integer> outs = outgoing.get (v);
            if (outs == null) {
               failed = true;
               break;
            }
            int best = -1;
            for (int g : outs) {
               if (used[g/2] && g != 2*k0) {
                  continue;
               }
               if (best == -1 || clockwiseBefore (he, h^1, g, best)) {
                  best = g;
               }
            }
            if (best == -1) {
               failed = true;
               break;
            }
            h = best;
            if (++count > nrim) {
               failed = true;
               break;
            }
         }
         if (failed || h != 2*k0) {
            myNumCapFailures++;
            continue;
         }
         int[] cycle = new int[loop.size()];
         for (int i=0; i<cycle.length; i++) {
            cycle[i] = loop.get(i);
         }
         int orient = cycleOrientation (cycle);
         if (orient > 0) {
            outers.add (cycle);
         }
         else if (orient < 0) {
            holes.add (cycle);
         }
         else {
            myNumCapFailures++;
         }
      }
      // assign holes to the smallest outer loop containing them
      ArrayList<ArrayList<int[]>> outerHoles = new ArrayList<>();
      double[] areas = new double[outers.size()];
      for (int i=0; i<outers.size(); i++) {
         outerHoles.add (new ArrayList<int[]>());
         areas[i] = Math.abs (approxArea (outers.get(i)));
      }
      for (int[] hole : holes) {
         int best = -1;
         for (int i=0; i<outers.size(); i++) {
            if (pointInCycle (hole[0], outers.get(i)) &&
                (best == -1 || areas[i] < areas[best])) {
               best = i;
            }
         }
         if (best == -1) {
            myNumCapFailures++;
            continue;
         }
         outerHoles.get(best).add (hole);
      }
      for (int i=0; i<outers.size(); i++) {
         ArrayList<Integer> poly = new ArrayList<>();
         for (int v : outers.get(i)) {
            poly.add (v);
         }
         if (outerHoles.get(i).size() > 0) {
            poly = bridgeHoles (poly, outerHoles.get(i));
            if (poly == null) {
               myNumCapFailures++;
               continue;
            }
         }
         ArrayList<int[]> tris = new ArrayList<>();
         if (!earClip (poly, tris)) {
            myNumCapFailures++;
            continue;
         }
         ArrayList<int[]> loops = new ArrayList<>();
         loops.add (outers.get(i));
         loops.addAll (outerHoles.get(i));
         CapTriangulation cap = new CapTriangulation (tris);
         cap.refine (loops, myCapSpacing > 0 ? myCapSpacing : wallEdgeLength());
         Vertex3d[] vtxs = new Vertex3d[cap.xy.size()];
         for (int k=0; k<vtxs.length; k++) {
            int p = cap.pid.get(k);
            if (p >= 0) {
               vtxs[k] = getVertex (
                  mesh, vtxMap, vkey (ZKEY, p, 0), p, zlow, columns);
            }
            else {
               Point2d xy = cap.xy.get(k);
               vtxs[k] = mesh.addVertex (new Point3d (xy.x, xy.y, zlow));
            }
         }
         for (int[] t : cap.tris) {
            mesh.addFace (vtxs[t[0]], vtxs[t[2]], vtxs[t[1]]);
         }
      }
   }

   /**
    * Triangulation of one cap region in the xy plane, which is improved by
    * Delaunay edge flips and by inserting interior points on a grid. Rim
    * edges (those used by only one triangle) are never flipped, and the
    * original points are kept, so the cap still matches the walls. The
    * tests are approximate, which is safe because each change is accepted
    * only if the triangles it creates are clearly counterclockwise.
    */
   private class CapTriangulation {
      ArrayList<Point2d> xy = new ArrayList<>();
      ArrayList<Integer> pid = new ArrayList<>(); // overlay point, or -1
      ArrayList<int[]> tris = new ArrayList<>();
      HashMap<Long,Integer> edgeTri = new HashMap<>(); // directed edge
      double myTol; // area tolerance

      CapTriangulation (ArrayList<int[]> ptris) {
         HashMap<Integer,Integer> local = new HashMap<>();
         for (int[] pt : ptris) {
            int[] t = new int[3];
            for (int k=0; k<3; k++) {
               Integer idx = local.get (pt[k]);
               if (idx == null) {
                  idx = xy.size();
                  local.put (pt[k], idx);
                  xy.add (myPointXY[pt[k]]);
                  pid.add (pt[k]);
               }
               t[k] = idx;
            }
            addTri (t);
         }
         myTol = 1e-12*mySize*mySize;
      }

      private long ekey (int a, int b) {
         return ((long)a << 32) | b;
      }

      private void setTri (int ti, int[] t) {
         tris.set (ti, t);
         for (int k=0; k<3; k++) {
            edgeTri.put (ekey (t[k], t[(k+1)%3]), ti);
         }
      }

      private void addTri (int[] t) {
         tris.add (t);
         setTri (tris.size()-1, t);
      }

      private double orient (int a, int b, int c) {
         Point2d A = xy.get(a), B = xy.get(b), C = xy.get(c);
         return (B.x-A.x)*(C.y-A.y) - (B.y-A.y)*(C.x-A.x);
      }

      // > 0 if d is inside the circumcircle of counterclockwise (a,b,c)
      private double inCircle (int a, int b, int c, int d) {
         Point2d D = xy.get(d);
         double ax = xy.get(a).x-D.x, ay = xy.get(a).y-D.y;
         double bx = xy.get(b).x-D.x, by = xy.get(b).y-D.y;
         double cx = xy.get(c).x-D.x, cy = xy.get(c).y-D.y;
         double a2 = ax*ax+ay*ay, b2 = bx*bx+by*by, c2 = cx*cx+cy*cy;
         return (ax*(by*c2-b2*cy) - ay*(bx*c2-b2*cx) + a2*(bx*cy-by*cx));
      }

      /**
       * Flips edge a->b if it is interior and not locally Delaunay. On
       * success, pushes the four outer edges of the quad.
       */
      private boolean flipIfNeeded (int a, int b, ArrayDeque<int[]> queue) {
         Integer t1 = edgeTri.get (ekey (a, b));
         Integer t2 = edgeTri.get (ekey (b, a));
         if (t1 == null || t2 == null) {
            return false;
         }
         int c = third (tris.get(t1), a, b);
         int d = third (tris.get(t2), b, a);
         if (c == d) {
            return false;
         }
         Point2d A = xy.get(a), B = xy.get(b), C = xy.get(c);
         double r2 = Math.max (A.distanceSquared(C), B.distanceSquared(C));
         r2 = Math.max (r2, A.distanceSquared(B));
         if (inCircle (a, b, c, d) <= 1e-10*r2*r2) {
            return false;
         }
         if (orient (a, d, c) <= myTol || orient (d, b, c) <= myTol ||
             edgeTri.containsKey (ekey (c, d))) {
            return false;
         }
         edgeTri.remove (ekey (a, b));
         edgeTri.remove (ekey (b, a));
         setTri (t1, new int[] { a, d, c });
         setTri (t2, new int[] { d, b, c });
         queue.add (new int[] { a, d });
         queue.add (new int[] { d, b });
         queue.add (new int[] { b, c });
         queue.add (new int[] { c, a });
         return true;
      }

      private int third (int[] t, int a, int b) {
         for (int k=0; k<3; k++) {
            if (t[k] != a && t[k] != b) {
               return t[k];
            }
         }
         return -1;
      }

      private void legalize (ArrayDeque<int[]> queue) {
         int maxFlips = 100*tris.size() + 1000;
         int nflips = 0;
         while (!queue.isEmpty() && nflips < maxFlips) {
            int[] e = queue.poll();
            if (flipIfNeeded (e[0], e[1], queue)) {
               nflips++;
            }
         }
      }

      /**
       * Makes the triangulation Delaunay, subject to the rim, then inserts
       * grid points of the given spacing that lie at least half a spacing
       * from every rim edge.
       */
      void refine (ArrayList<int[]> loops, double h) {
         ArrayDeque<int[]> queue = new ArrayDeque<>();
         for (int[] t : tris) {
            for (int k=0; k<3; k++) {
               queue.add (new int[] { t[k], t[(k+1)%3] });
            }
         }
         legalize (queue);
         if (!(h > 0)) {
            return;
         }
         double xmin = Double.POSITIVE_INFINITY, xmax = -xmin;
         double ymin = xmin, ymax = -xmin;
         for (int[] loop : loops) {
            for (int p : loop) {
               Point2d P = myPointXY[p];
               xmin = Math.min (xmin, P.x); xmax = Math.max (xmax, P.x);
               ymin = Math.min (ymin, P.y); ymax = Math.max (ymax, P.y);
            }
         }
         if ((xmax-xmin)/h * (ymax-ymin)/h > 1e6) {
            return; // too many points
         }
         double minDist = 0.5*h;
         // grid aligned to the origin, so adjacent regions match up
         for (long i=(long)Math.ceil(xmin/h); i*h<=xmax; i++) {
            for (long j=(long)Math.ceil(ymin/h); j*h<=ymax; j++) {
               Point2d g = new Point2d (i*h, j*h);
               if (rimDistanceExceeds (g, loops, minDist)) {
                  insertPoint (g, queue);
               }
            }
         }
      }

      private boolean rimDistanceExceeds (
         Point2d g, ArrayList<int[]> loops, double dist) {
         double d2 = dist*dist;
         for (int[] loop : loops) {
            for (int k=0; k<loop.length; k++) {
               Point2d P = myPointXY[loop[k]];
               Point2d Q = myPointXY[loop[(k+1)%loop.length]];
               double ux = Q.x-P.x, uy = Q.y-P.y;
               double wx = g.x-P.x, wy = g.y-P.y;
               double uu = ux*ux+uy*uy;
               double s = (uu > 0 ? (wx*ux+wy*uy)/uu : 0);
               s = Math.max (0, Math.min (1, s));
               double dx = wx-s*ux, dy = wy-s*uy;
               if (dx*dx+dy*dy < d2) {
                  return false;
               }
            }
         }
         return true;
      }

      private void insertPoint (Point2d g, ArrayDeque<int[]> queue) {
         int gi = xy.size();
         xy.add (g);
         pid.add (-1);
         for (int ti=0; ti<tris.size(); ti++) {
            int[] t = tris.get(ti);
            if (orient (t[0], t[1], gi) > myTol &&
                orient (t[1], t[2], gi) > myTol &&
                orient (t[2], t[0], gi) > myTol) {
               setTri (ti, new int[] { t[0], t[1], gi });
               addTri (new int[] { t[1], t[2], gi });
               addTri (new int[] { t[2], t[0], gi });
               queue.add (new int[] { t[0], t[1] });
               queue.add (new int[] { t[1], t[2] });
               queue.add (new int[] { t[2], t[0] });
               legalize (queue);
               return;
            }
         }
         // not strictly inside any triangle (outside the region)
         xy.remove (gi);
         pid.remove (gi);
      }
   }

   /**
    * Returns {@code true} if, going clockwise from the direction of
    * half-edge h0, the direction of half-edge g is reached before that of
    * half-edge f. All three half-edges leave the same point.
    */
   private boolean clockwiseBefore (HalfEdgeList he, int h0, int g, int f) {
      // The clockwise angle from h0 is 360 degrees less the
      // counterclockwise one, so the direction that comes later
      // counterclockwise from h0 comes earlier clockwise.
      int cg = ccwAfter (he, h0, g);
      int cf = ccwAfter (he, h0, f);
      if (cg != cf) {
         return cg > cf;
      }
      // in the same half-turn from h0: g is later counterclockwise if it
      // is counterclockwise from f
      return orientPoints (he.from.get(h0), he.to.get(f), he.to.get(g)) > 0;
   }

   /**
    * Returns 0 if half-edge g has the same direction as h0, 1 if it lies
    * counterclockwise within (0, 180] degrees of h0, and 2 otherwise. Both
    * half-edges leave the same point. Directions are determined from the
    * points, since rim edges created by notch filling have no supporting
    * edge of B.
    */
   private int ccwAfter (HalfEdgeList he, int h0, int g) {
      int v = he.from.get(h0);
      int w0 = he.to.get(h0);
      int wg = he.to.get(g);
      int c = orientPoints (v, w0, wg);
      if (c > 0) {
         return 1;
      }
      else if (c < 0) {
         return 2;
      }
      else {
         // collinear: same direction or opposite
         Point2d pv = myPointXY[v];
         Point2d p0 = myPointXY[w0];
         Point2d pg = myPointXY[wg];
         double dot = (p0.x-pv.x)*(pg.x-pv.x) + (p0.y-pv.y)*(pg.y-pv.y);
         return dot > 0 ? 0 : 1;
      }
   }

   /**
    * Returns the number of directed constraint edges that had visible cells
    * from more than one face on the same side, in the last call to {@link
    * #createSolid}. This should be 0.
    */
   public int numOverlapErrors() {
      return myNumOverlapErrors;
   }

   /**
    * Returns the number of wall panels created by the last call to {@link
    * #createSolid}.
    */
   public int numWalls() {
      return myNumWalls;
   }

   /**
    * Returns the number of wall panels with zero height difference, which
    * occur where B touches itself.
    */
   public int numZeroWalls() {
      return myNumZeroWalls;
   }

   /**
    * Returns the number of failures in building the cap, in the last call
    * to {@link #createSolid}. This should be 0.
    */
   public int numCapFailures() {
      return myNumCapFailures;
   }
}
