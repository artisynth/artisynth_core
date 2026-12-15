package maspack.collision;

import java.util.*;
import java.io.*;

import maspack.util.BooleanHolder;
import maspack.matrix.*;
import maspack.collision.IntersectionPoint;
import maspack.geometry.*;
import maspack.render.RenderableUtils;
import maspack.util.*;

/**
 * Computes the intersection between two triangular meshes, {@code mesh0} and
 * {@code mesh1}, and uses it to find contact regions and to construct CSG
 * (constructive solid geometry) meshes. The intersection is described by
 * <i>intersection contours</i> ({@link IntersectionContour}): sequences of
 * {@link IntersectionPoint}s along which the surfaces of the two meshes
 * cross.
 *
 * <h2>Functionality</h2>
 *
 * <ul>
 * <li><b>Contours:</b> {@link #findContours} returns the intersection
 * contours between two meshes.
 *
 * <li><b>Penetration regions:</b> {@link
 * #findContoursAndRegions(PolygonalMesh,RegionType,PolygonalMesh,RegionType)
 * findContoursAndRegions()} also finds, on each mesh, the {@link
 * PenetrationRegion}s bounded by the contours that lie inside (or outside)
 * the other mesh. Contours and regions are returned in a {@link
 * ContactInfo}, which can derive further contact information from them,
 * such as penetrating vertices and contact planes; this is the basis of
 * contact handling in {@link SurfaceMeshCollider}. {@link
 * #findRegions(RegionType,RegionType) findRegions()} finds regions for the
 * most recently computed contours.
 *
 * <li><b>CSG operations:</b> {@link #findIntersection}, {@link #findUnion},
 * {@link #findDifference01}, {@link #findDifference10}, {@link
 * #findMesh0Inside}, {@link #findMesh0Outside}, {@link #findMesh1Inside}
 * and {@link #findMesh1Outside} return the boundary mesh of the
 * corresponding volume. {@link #createCSGMesh(RegionType,RegionType)}
 * builds such a mesh from the meshes of the most recent intersection query,
 * so that several CSG meshes can be built for one pair of meshes.
 * </ul>
 *
 * <p>Both meshes must be triangular, and their vertex positions are taken in
 * world coordinates (as given by each mesh's mesh-to-world transform). Meshes
 * are normally closed, manifold and consistently oriented with outward
 * normals. Open meshes are also supported, with some restrictions (see
 * {@link #createCSGMesh(RegionType,RegionType)}). Tolerances used
 * internally are relative to the size of the meshes. Relevant settings
 * include {@link #setReconditionTol}, {@link #setCSGBVTreeType} and {@link
 * #setRemoveZeroAreaFaces}. An intersector stores the results of its most
 * recent query and is not thread-safe.
 *
 * <h2>How it works</h2>
 *
 * <h3>Finding contours</h3>
 *
 * <p>Contours are made of the points where an edge of one mesh crosses a
 * face of the other. To find candidates, the bounding volume trees of the
 * two meshes are traversed together to find overlapping leaf nodes. Within
 * these, fast box and plane tests rule out most face pairs, and the
 * remaining edge-face pairs are tested for intersection. Each test uses
 * exact arithmetic with symbolic perturbation ({@link
 * maspack.geometry.RobustPreds}), so that it always gives a definite
 * answer, even in degenerate cases such as a vertex lying exactly on a
 * face, and all answers are mutually consistent.
 *
 * <p>Each new intersection point seeds a contour, which is traced across
 * the meshes: from a point where an edge crosses a face, the next point is
 * found by intersecting the triangles next to that crossing, and so on
 * until the contour closes or reaches an open mesh edge. Tracing is
 * combinatorial, and every crossing found is recorded so that it belongs to
 * only one contour. Contours on closed meshes are always closed. Each
 * contour is oriented so that the inside part of {@code mesh0} lies to its
 * left and the inside part of {@code mesh1} lies to its right. Contours
 * that enclose no area, which arise when the meshes merely touch, are
 * removed. Points that coincide within tolerance are marked as coincident.
 *
 * <h3>Finding penetration regions</h3>
 *
 * <p>A region is grown on one mesh starting from a contour, whose
 * orientation tells which side belongs to the region. Each time the
 * contour crosses a mesh edge, the end of the edge on that side gives
 * either a mesh vertex, from which the region is flooded across edges not
 * crossed by contours, or a point of another contour, which then also
 * bounds the region. The area of each partly covered face is accumulated
 * along the way. Contours confined to a single face are grouped afterward
 * by nesting. Contours that do not divide a mesh are ignored.
 *
 * <h3>CSG operations</h3>
 *
 * <p>A CSG mesh is made of the parts of each mesh that lie inside or outside
 * the other, as selected by the region types. By default it is computed by
 * an engine based on winding levels, which uses the two meshes but not the
 * contours (an older engine, based on contours and region labels, can be
 * selected with {@link #setUseNewCSGEngine}). It is built in five steps:
 *
 * <ol>
 * <li><b>Intersection points:</b> every crossing of an edge of one mesh with
 * a face of the other is found by an exact segment-triangle test. To make
 * coincident and coplanar configurations definite, {@code mesh0} is
 * displaced symbolically by an infinitesimal offset along its normals, in a
 * direction that depends on the operation, with remaining ties broken by
 * index-based symbolic perturbation. Each crossing becomes one output
 * vertex, shared by both meshes, and each pair of intersecting faces is
 * joined by one seam segment between two of these points.
 *
 * <li><b>Levels:</b> each vertex gets an integer level, the winding number
 * of the other mesh about it. Along an edge, the level changes by +1 or -1
 * at each crossing, which fixes the relative levels within each connected
 * component; one ray test per component anchors them. The level determines
 * how many copies of each part of a mesh belong to the result (0 or 1 for
 * well-formed inputs; negative means reversed).
 *
 * <li><b>Assembly:</b> the retained pieces of each edge are found by pairing
 * start and end events along it, which depends only on the counts and not
 * on the exact order of nearly coincident points. Seam segments are
 * directed by the crossing signs, and the edge pieces and seam segments of
 * each face are linked into loops and triangulated, followed by edge flips
 * that remove slivers where possible. Faces with no crossings are copied
 * unchanged, and faces of the subtracted mesh in a difference are reversed.
 *
 * <li><b>Mesh build:</b> since all topological decisions are exact, the
 * result is closed and manifold when the inputs are; pinched vertices are
 * split, and zero-volume pieces are removed. Degenerate input
 * configurations can still leave zero-length edges and zero-area
 * triangles.
 *
 * <li><b>Cleanup:</b> if {@link #setReconditionTol} is {@code > 0}, short
 * edges are welded, ill-shaped triangles are removed by {@link
 * maspack.geometry.MeshReconditioner}, and zero-thickness sheets (coincident
 * opposite-facing faces) are cancelled, at the cost of a deviation bounded
 * by the tolerance. This is recommended when CSG operations are cascaded.
 * </ol>
 */
public class SurfaceMeshIntersector {

   public static boolean writeErrorFiles = true;

   /**
    * Describes which penetration regions should be computed for
    * a particular mesh intersecting with another mesh.
    */
   public enum RegionType {
      /**
       * Do not compute any penetration regions
       */
      NONE,
      
      /**
       * Compute the penetration regions that are <i>inside</i>
       * the other mesh. 
       */
      INSIDE,
      
      /**
       * Compute the penetration regions that are <i>outside</i>
       * the other mesh. 
       */
      OUTSIDE,
   }

   /**
    * Describes CSG and intersection operations between two meshes, {@code
    * mesh0} and {@code mesh1}.
    */
   public enum CSG {
      /**
       * Intersection between the meshes.
       */
      INTERSECTION,

      /**
       * Union between the meshes.
       */
      UNION,

      /**
       * Difference operation defined by mesh0 - mesh1.
       */
      DIFFERENCE01,

      /**
       * Difference operation defined by mesh1 - mesh0.
       */
      DIFFERENCE10,

      /**
       * Portion of mesh0 that is inside the intersection.
       */
      MESH0_INSIDE,

      /**
       * Portion of mesh0 that is outside the intersection.
       */
      MESH0_OUTSIDE,

      /**
       * Portion of mesh1 that is inside the intersection.
       */
      MESH1_INSIDE,

      /**
       * Portion of mesh1 that is outside the intersection.
       */
      MESH1_OUTSIDE,

      /**
       * No operation
       */
      NONE
   }


   private static boolean printContours = false;
   private static boolean useEmptySegmentProjection = true;

   private static final double EPS = 1e-10;
   private static final double DOUBLE_PREC = 2.0e-13;
   private static final double MACHINE_PREC = 2.220446049250313e-16;
   // Multiplier for the round-off error estimate used to determine whether
   // the inside area of a face is zero. Inside areas that are zero up to
   // round-off have been observed at up to about 2 times the basic
   // estimate, while genuine (if tiny) areas have been observed at 100 times
   // or more.
   private static final double AREA_ROUNDOFF_FACTOR = 20;
//   boolean myCheckCoincidentOrdering = false;

   boolean removeZeroAreaFaces = true;
   // remove contours that enclose no area. See removeDegenerateContours()
   boolean myRemoveDegenerateContours = true;
   double myReconditionTol = 0;
   // tree type used for CSG operations, and for the current operation
   BVTree.Type myCSGBVTreeType = BVTree.Type.AABB;
   private BVTree.Type myTreeType = BVTree.Type.DEFAULT;
   static boolean mergeCoincidentMips = true;

   boolean regionAddingDebug = false;
   boolean traceContourDebug = false;

   PolygonalMesh myMesh0;  // first mesh to be intersected
   PolygonalMesh myMesh1;  // second mesh to be intersected

   double myPositionTol = 0;
   double myAreaTol = 0;
   double myMaxLength = 0;

   public boolean mySilentP = true;
   public static boolean debug = false;
   public static boolean debug2 = false;
   public static RigidTransform3d debugTBW = null;

   public boolean triangulationError = false;
   public boolean coincidentError = false;
   
   class EdgeInfo {

      class PointData {
         IntersectionPoint pnt;
         double s;

         PointData (IntersectionPoint p) {
            s = project (p);
            pnt = p;
         }
         
         PointData (IntersectionPoint p, double s) {
            this.s = s;
            pnt = p;
         }
      }

      PointData[] myMips;
      int myNumMips;

      HalfEdge myEdge;
      Vector3d myUdir;
      double myUlen;
      Point3d myTail;

      private String rangeErrorMessage(int idx) {
         return "Index: "+idx+", numMips=" + myNumMips;
      }

      EdgeInfo (HalfEdge edge) {
         Point3d head = new Point3d();
         myMips = new PointData[8];
         myNumMips = 0;
         myEdge = edge;
         myUdir = new Vector3d();
         myTail = new Point3d();
         edge.getTail().getWorldPoint (myTail);
         edge.getHead().getWorldPoint (head);
         myUdir.sub (head, myTail);
         myUlen = myUdir.norm();
         myUdir.scale (1/myUlen);
      }

      private PointData[] resizeBuffer (
         PointData[] oldBuffer, int minCap) {
         
         int oldCap = oldBuffer.length;
         int newCap = oldCap + (oldCap >> 1);
         if (newCap < minCap) {
            newCap = minCap;
         }
         return Arrays.copyOf(oldBuffer, newCap);
      }

      private void ensureMipsCapacity (int minCap) {
         if (myMips.length < minCap) {
            myMips = resizeBuffer (myMips, minCap);
         }
      }

      int numMips() {
         return myNumMips;
      }

      IntersectionPoint getMip (int idx) {
         if (idx >= myNumMips) {
            throw new IndexOutOfBoundsException (rangeErrorMessage(idx));
         }
         return myMips[idx].pnt;
      }

      PointData getMipData (int idx) {
         if (idx >= myNumMips) {
            throw new IndexOutOfBoundsException (rangeErrorMessage(idx));
         }
         return myMips[idx];
      }

      void addMip (IntersectionPoint mip) {
         ensureMipsCapacity (myNumMips+1);
         myMips[myNumMips++] = new PointData(mip);
      }

      void addMip (int idx, IntersectionPoint mip, double s) {
         if (idx < 0 || idx > myNumMips) {
            throw new IndexOutOfBoundsException (rangeErrorMessage(idx));
         }
         ensureMipsCapacity (myNumMips+1);
         if (idx != myNumMips) {
            System.arraycopy (myMips, idx, myMips, idx+1, myNumMips-idx);
         }
         myMips[idx] = new PointData(mip, s);
         myNumMips++;
      }

      void setMip (int idx, IntersectionPoint mip) {
         if (idx >= myNumMips) {
            throw new IndexOutOfBoundsException (rangeErrorMessage(idx));
         }
         myMips[idx].pnt = mip;
      }

      IntersectionPoint removeMip (int idx) {
         if (idx >= myNumMips) {
            throw new IndexOutOfBoundsException (rangeErrorMessage(idx));
         }
         PointData data = myMips[idx];
         int numMoved = myNumMips-idx-1;
         if (numMoved > 0) {
            System.arraycopy (myMips, idx+1, myMips, idx, numMoved);
         }
         myMips[--myNumMips] = null;
         return data.pnt;
      }

      int indexOfMip (IntersectionPoint mip) {
         for (int i=0; i<myNumMips; i++) {
            if (myMips[i].pnt == mip) {
               return i;
            }
         }
         return -1;                    
      }



      double distance (Point3d p) {
         Vector3d tmp = new Vector3d();
         tmp.sub (p, myTail);
         tmp.cross (myUdir, tmp);
         return tmp.norm();
      }

      double project (Point3d p, HalfEdge edge, boolean reverse) {
         Vector3d tmp = new Vector3d();
         tmp.sub (p, myTail);
         double s = tmp.dot(myUdir);
         if (!(reverse ^ (edge==myEdge))) {
            s = myUlen - s;
         }
         return s;
      }

      double project (Point3d p) {
         Vector3d tmp = new Vector3d();
         tmp.sub (p, myTail);
         return tmp.dot(myUdir);
      }

      double dot (Vector3d v, HalfEdge edge, boolean reverse) {
         double d = myUdir.dot(v);
         if (!(reverse ^ (edge==myEdge))) {
            d = -d;
         }
         return d;
      }

      double dot (Vector3d v, HalfEdge edge) {
         double d = myUdir.dot(v);
         if (edge != myEdge) {
            d = -d;
         }
         return d;
      }
   };

   public boolean getSilent() {
      return mySilentP;
   }
   
   public void setSilent (boolean silent) {
      mySilentP = silent;
   }

   public boolean getWriteErrorFiles() {
      return writeErrorFiles;
   }

   public void setWriteErrorFiles (boolean enable) {
      writeErrorFiles = enable;
   }

   /**
    * Queries whether zero area faces should be removed when constructing CSG
    * primitives. See {@link #setRemoveZeroAreaFaces}.
    */
   public boolean getRemoveZeroAreaFaces() {
      return removeZeroAreaFaces;
   }

   /**
    * Sets whether zero area faces should be removed when constructing CSG
    * primitives. This applies to faces that are crossed by intersection
    * contours: such a face is taken to have zero area if the area of its
    * portion within a penetration region is less than an estimate of the
    * round-off error, given by a small multiple of machine precision times
    * the maximum ``radius'' of the two meshes times the face's longest edge
    * length.
    */
   public void setRemoveZeroAreaFaces (boolean enable) {
      removeZeroAreaFaces = enable;
   }
   
   /**
    * Queries the relative reconditioning tolerance for CSG meshes. See
    * {@link #setReconditionTol}.
    *
    * @return relative reconditioning tolerance
    */
   public double getReconditionTol() {
      return myReconditionTol;
   }

   /**
    * Sets a relative tolerance for reconditioning the meshes produced by
    * CSG operations. If this is {@code > 0}, then each CSG mesh is
    * processed by {@link MeshReconditioner}, to remove ill-conditioned
    * triangles, using as both the minimum altitude and the maximum surface
    * deviation an absolute tolerance given by {@code tol} times the larger
    * of the radii of the two input meshes. This can improve robustness when
    * CSG operations are cascaded, at the expense of a small deviation from
    * the exact geometry. The input meshes are not reconditioned; inputs
    * with ill-conditioned triangles that do not come from CSG operations
    * (such as zero-area triangles patching T-junctions) should be
    * reconditioned by the application, using {@link MeshReconditioner}. The tolerance should be well above the relative
    * position tolerance used by the intersector (around {@code 2e-13}) and
    * well below the relative size of features of interest; values between
    * {@code 1e-8} and {@code 1e-6} are typical. The default value is 0,
    * which disables reconditioning.
    *
    * @param tol relative reconditioning tolerance
    */
   public void setReconditionTol (double tol) {
      myReconditionTol = tol;
   }

   /**
    * Queries the type of bounding volume tree used for CSG operations. See
    * {@link #setCSGBVTreeType}.
    *
    * @return tree type for CSG operations
    */
   public BVTree.Type getCSGBVTreeType() {
      return myCSGBVTreeType;
   }

   /**
    * Sets the type of bounding volume tree used to find the intersections
    * between the meshes of a CSG operation. If a mesh's own tree (returned
    * by {@link MeshBase#getBVTree}) is of this type, it is used; otherwise,
    * a temporary tree of this type is created. {@link BVTree.Type#DEFAULT}
    * causes each mesh's own tree to be used. The default value is {@link
    * BVTree.Type#AABB}, which is much faster to build than an OBB tree,
    * which is otherwise the default for fixed meshes (including CSG
    * results). Other intersection queries (such as {@link #findContours})
    * always use each mesh's own tree.
    *
    * @param type tree type for CSG operations
    */
   public void setCSGBVTreeType (BVTree.Type type) {
      myCSGBVTreeType = (type == null ? BVTree.Type.DEFAULT : type);
   }

   /**
    * Returns the tree for {@code mesh} used for intersection, according to
    * {@link #myTreeType}.
    */
   private BVTree getBVTree (PolygonalMesh mesh) {
      BVTree.Type type = myTreeType;
      if (type == BVTree.Type.DEFAULT ||
          mesh.getEffectiveBVTreeType() == type) {
         return mesh.getBVTree();
      }
      else {
         return mesh.createBVTree (type);
      }
   }

   /**
    * Returns the absolute reconditioning tolerance for the current meshes,
    * which is the relative tolerance times the maximum mesh radius.
    */
   private double reconditionTol() {
      return myReconditionTol*myMaxLength/2;
   }

   /*
    * List of contours generated by the most recent intersection operation.
    */
   ArrayList<IntersectionContour> myContours;

   // returns the index of contour with respect to myContours
   private int getContourIndex (IntersectionContour c) {
      return myContours.indexOf(c);
   }

   // temporary intersection point used when building the contour
   IntersectionPoint myWorkPoint = new IntersectionPoint();

   /*
    * For each edge, remember all the intersection points, in order to
    * determine inside boundary vertices.
    */
   LinkedHashMap<HalfEdge,EdgeInfo> myEdgeInfos =
      new LinkedHashMap<HalfEdge,EdgeInfo>();
   
   FaceCalculator[] myFaceCalcs0;
   FaceCalculator[] myFaceCalcs1;

   /*
    * For each edge-face pair between which an intersection has been found,
    * remember the contour. This allows duplicate intersections to be prevented.
    */
   protected HashMap<EdgeFacePair,IntersectionContour> 
      myEdgeFaceIntersections = 
      new LinkedHashMap<EdgeFacePair,IntersectionContour>();
   
   /**
    * Class to identity of unqiue edge-face pair and allow it to
    * be used as a hash key.
    */
   static class EdgeFacePair {
      HalfEdge myEdge;
      Face myFace;
      
      EdgeFacePair() {
      }
      
      EdgeFacePair (HalfEdge edge, Face face) {
         set (edge, face);
      }
      
      public void set (HalfEdge edge, Face face) {
         myEdge = edge;
         myFace = face;
      }
      
      public boolean equals (Object obj) {
         if (obj instanceof EdgeFacePair) {
            EdgeFacePair other = (EdgeFacePair)obj;
            return other.myEdge == myEdge && other.myFace == myFace;
         }
         else {
            return false;
         }
      }
      
      public int hashCode() {
         return myEdge.hashCode() + myFace.hashCode();
      }
   }

   private PolygonalMesh getMesh (int num) {
      if (num == 0) {
         return myMesh0;
      }
      else if (num == 1) {
         return myMesh1;
      }
      else {
         throw new InternalErrorException ("mesh number should be 0 or 1");
      }
   }

//   /**
//    * String representation of a half edge using its head and tail indices
//    */
//   public static String toString (HalfEdge he) {
//      return he.getTail().getIndex() + "-" + he.getHead().getIndex();
//   }

//   /**
//    * String representation of a half edge using its face indices
//    */
//   public static String toFaceString (HalfEdge he) {
//      Face f0 = he.getFace();
//      Face f1 = he.getOppositeFace();
//      String s0 = (f0 != null ? ""+f0.getIndex() : "NUL");
//      String s1 = (f1 != null ? ""+f1.getIndex() : "NUL");
//      return s0 + "-" + s1;
//   }

   private static String pad (String str, int len) {
      while (str.length() < len) {
         str += " ";
      }
      return str;
   }
   
   public String toString (IntersectionPoint p) {
      return toString (p, RigidTransform3d.IDENTITY);
   }
   
   /**
    * Comprehensive string representation of a mesh intersection point,
    * showing most relevant information. Used for debugging.
    * 
    * The string contains the following information:
    * 
    * 1) index of the point with respect to the contour
    * 2) the degeneracy code for the intersection (as a two digit hex number)
    * 3) 'C' if the point is coincident, or ' ' otherwise
    * 4) the point's edge and face, if edge belongs to mesh, or
    *    the point's face and edge
    * 5) the segment faces of the point with respect to the mesh and the
    *    other mesh (or blank if this is the last point of an open contour)
    * 6) the point's coordinates   
    */
   public String toString (IntersectionPoint p, RigidTransform3d T) {
      NumberFormat ifmt = new NumberFormat ("%3d");
      NumberFormat dfmt = new NumberFormat ("%2x");
      int dgen = p.getDegeneracies();
      String dstr = (dgen != 0 ? dfmt.format(dgen) : "  ");
      String prefix = 
         ifmt.format(p.contourIndex)+" "+dstr+
                     " "+(p.isCoincident() ? "C " : "  ");

      if (p.edge.getHead().getMesh() == myMesh0) {
         prefix += ("E" + pad(p.edge.faceStr(), 10) +
                    "F"+ pad(""+p.face.getIndex(), 10));
      }
      else {
         prefix += ("F"+ pad(""+p.face.getIndex(), 10) +
                    "E" + pad(p.edge.faceStr(), 10));                    
      }

      int idx = p.contourIndex;
      Face face0 = p.contour.findSegmentFace (idx, myMesh0);
      Face face1 = p.contour.findSegmentFace (idx, myMesh1);
      
      String faceStr0 = (face0 != null ? " F"+face0.getIndex() : "NULL");
      String faceStr1 = (face1 != null ? " F"+face1.getIndex() : "NULL");

      prefix += (" " + pad(faceStr0,6) + pad(faceStr1,6) + " ");

      Point3d pnt = new Point3d();
      pnt.transform (T, p);
      String str = prefix + pnt.toString ("%g");
      return str;
   }
   
   /*
    * Add a new intersection point <code>mip</code> to a contour.
    * 
    * Return true if mip is a new intersection and the add is successful, or if
    * the contour already contains this intersection and is thereby closed. 
    *
    * Answer false on failure. Fail if the edge-face intersection has already
    * been found in another contour.
    */   
   private boolean addContourPoint (
      IntersectionPoint mip, IntersectionContour contour) {
      
      EdgeFacePair edgeFace = new EdgeFacePair (mip.edge, mip.face);
      IntersectionContour otherContour = 
         myEdgeFaceIntersections.get (edgeFace);
      
      if (otherContour == null) { // new edge-face combination
         myEdgeFaceIntersections.put (edgeFace, contour);
         mip.contour = contour;
         mip.contourIndex = contour.size();
         contour.add (mip);
         /*
          * Give the edge a chance to remember the closest intersecting face to
          * each vertex.
          */
         addIntersectionToEdge (mip);
         return true;
      }
      if (otherContour == contour) {
         if (!mip.matches (contour.get (0))) {
            // Comment in earlier version of code, not sure what this means:
            //
            // "If contour already contains this intersection but intersection 
            // is not the contour's first point, remove the initial mips up to
            // but not including the first occurrence of this intersection and 
            // make them into a separate non-closed contour."
            if (traceContourDebug) {
               System.out.println ("Bad mip match!");
            }
            
            return false;
         }
         contour.isClosed = true;
         contour.isContinuable = false;
         return true;
      }
      return false;      
   }
   
   /**
    * Remove the internal data associated with an intersection point
    * <code>mip</code>.
    */
   private void removeContourPoint (IntersectionPoint mip) {
      EdgeFacePair edgeFace = new EdgeFacePair (mip.edge, mip.face);

      myEdgeFaceIntersections.remove (edgeFace);
      removeIntersectionFromEdge (mip);
   }
   
   /**
    * Finds and returns a list of the intersection contours between two meshes.
    * If no contours are found the list will have a length of 0. Each
    * contour is composed of a list of {@link IntersectionPoint}s, the segments
    * between which comprise the boundary between the portions of each mesh
    * which are <i>inside</i> or <code>outside</code> the intersection
    * volume. The contours are oriented so that as they traverse the mesh (in
    * increasing point order), the inside portion of <code>mesh0</code> is to
    * the left (counterclockwise orientation), while the inside portion of
    * <code>mesh1</code> is to the right (clockwise orientation).
    *
    * <p>If both meshes are closed, the resulting intersection contours will be
    * closed. If one or both meshes are open, then one or more contours may
    * also be open.
    *
    * @param mesh0 first mesh 
    * @param mesh1 second mesh 
    * @return list of the intersection contours
    */
   public ArrayList<IntersectionContour> findContours (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      if (mesh0 != mesh1) {
         if (mesh0.canSelfIntersect) {
            if (findContours (mesh0, mesh0).size() > 0) {
               throw new RuntimeException ("self-intersecting mesh");
            }
         }
         if (mesh1.canSelfIntersect) {
            if (findContours (mesh1, mesh1).size() > 0) {
               throw new RuntimeException ("self-intersecting mesh");
            }
         }
      }
      long tp = CsgProfiler.start();
      this.myMesh0 = mesh0;
      this.myMesh1 = mesh1;
      double maxRadius =
         Math.max(RenderableUtils.getRadius(mesh0),
                  RenderableUtils.getRadius(mesh1));
      myMaxLength = 2*maxRadius;
      myPositionTol = DOUBLE_PREC*maxRadius;
      myAreaTol = DOUBLE_PREC*maxRadius*maxRadius;

      mesh0.updateFaceNormals();
      mesh1.updateFaceNormals();
      
      if (!mesh0.isTriangular() | !mesh1.isTriangular()) {
         throw new RuntimeException ("collision with non-triangular mesh");
      }
      tp = CsgProfiler.mark (CsgProfiler.Phase.SETUP, tp);
     
      // Use the meshes' bounding hierarchies to find candidate nodes where
      // triangles may be overlapping.
      BVTree bvh0 = getBVTree (mesh0);
      BVTree bvh1 = (mesh1 == mesh0 ? bvh0 : getBVTree (mesh1));
      tp = CsgProfiler.mark (CsgProfiler.Phase.BVH_BUILD, tp);
      ArrayList<BVNode> nodes0 = new ArrayList<BVNode>();
      ArrayList<BVNode> nodes1 = new ArrayList<BVNode>();
      bvh0.intersectTree (nodes0, nodes1, bvh1);
      tp = CsgProfiler.mark (CsgProfiler.Phase.BVH_TRAVERSE, tp);

      // Look for overlapping triangles and use these as the starting point for
      // tracing the intersection contours. If no contours are found,
      // intersected will be false.
      ArrayList<IntersectionContour> contours =
         findIntersectionContours (nodes0, nodes1);
      CsgProfiler.mark (CsgProfiler.Phase.CONTOURS, tp);
      return contours;
   }

   /**
    * Finds either the <i>inside</i> or <i>outside</i> penetration regions for
    * the meshes and contours associated with the most recent call to either
    * {@link #findContours}, {@link
    * #findContoursAndRegions(PolygonalMesh,PolygonalMesh)}, or {@link
    * #findContoursAndRegions(PolygonalMesh,RegionType,PolygonalMesh,RegionType)}.
    * The type of region (inside, outside, or none) that should be computed for
    * each mesh is controlled by the arguments <code>regions0</code> and
    * <code>regions1</code>.  This method functions identically to {@link
    * #findContoursAndRegions(PolygonalMesh,RegionType,PolygonalMesh,RegionType)},
    * except that the meshes and contours are those associated with the last of
    * the aforementioned calls. If no such previous call was made, this method
    * throws an {@link IllegalStateException}. If the call did not result in an
    * intersection, this method returns <code>null</code>.
    * 
    * @param regions0 specifies which type of penetration regions should
    * be computed for the first mesh
    * @param regions1 specifies which type of penetration regions should
    * be computed for the second mesh
    * @return a <code>ContactInfo</code> structure containing the computed
    * region information, or <code>null</code> if no intersection was
    * previously found.
    */
   public ContactInfo findRegions (RegionType regions0, RegionType regions1) {
      
      if (myContours == null) {
         throw new IllegalStateException (
            "No previous call was made to generate intersection contours");
      }
      if (myContours.size() > 0) {
         return findRegions (
            myContours, myMesh0, regions0, myMesh1, regions1);
      }
      else {
         return null;
      }
   }

   /**
    * Finds the intersection contours between two meshes, as described by
    * {@link #findContours}, and then processes these further to determine
    * <i>inside</i> penetration regions on each mesh. This is
    * identical to the call
    * <pre>
    *   findContoursAndRegions (mesh0, true, mesh1, true);
    * </pre>
    * and for more information see the documentation for
    * {@link
    * #findContoursAndRegions(PolygonalMesh,RegionType,PolygonalMesh,RegionType)}.
    *
    * @param mesh0 first mesh 
    * @param mesh1 second mesh 
    * @return {@link ContactInfo} object containing the contours and regions,
    * or <code>null</code> if there is no intersection.
    */
   public ContactInfo findContoursAndRegions (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      return findContoursAndRegions (
         mesh0, RegionType.INSIDE, mesh1, RegionType.INSIDE);
   }

   /**
    * Finds the intersection contours between two meshes, as described by
    * {@link #findContours}, and then processes these further to determine
    * either the <i>inside</i> or <i>outside</i> penetration regions for
    * each mesh. These are the sub-regions of the mesh which are either
    * <code>inside</code> or <code>outside</code> of the intersection
    * volume. The type of region (inside, outside, or none) that should
    * be computed for each mesh is controlled by the arguments 
    * <code>regions0</code> and <code>regions1</code>. 
    * Contours that do not partition a mesh into distinct regions are ignored.
    *
    * <p>The region information for each mesh, along with the generated
    * contours, is returned in a {@link ContactInfo} object, for which the
    * methods {@link ContactInfo#getContours}, {@link ContactInfo#getRegions
    * getRegions(0)}, and {@link ContactInfo#getRegions getRegions(1)} can be
    * used to query the contours and the respective regions for
    * <code>mesh0</code> and <code>mesh1</code>. 
    * 
    * <p>If no intersection contours are discovered between the two
    * meshes, the contour list returned in the {@link ContactInfo}
    * will have zero length.
    *
    * @param mesh0 first mesh 
    * @param regions0 specifies which type of penetration regions should
    * be computed for <code>mesh0</code>
    * @param mesh1 second mesh 
    * @param regions1 specifies which type of penetration regions should
    * be computed for <code>mesh1</code>
    * @return {@link ContactInfo} object containing the contours and regions
    */
   public ContactInfo findContoursAndRegions (
      PolygonalMesh mesh0, RegionType regions0,
      PolygonalMesh mesh1, RegionType regions1) {
      return findContoursAndRegions (
         mesh0, regions0, mesh1, regions1, VertexContactType.NEAREST_FACE);
   }

   /**
    * Identical to {@link
    * #findContoursAndRegions(PolygonalMesh,RegionType,PolygonalMesh,RegionType)},
    * except that {@code contactType} specifies how the penetrating points
    * of the returned {@link ContactInfo} should be determined.
    *
    * @param mesh0 first mesh 
    * @param regions0 specifies which type of penetration regions should
    * be computed for <code>mesh0</code>
    * @param mesh1 second mesh 
    * @param regions1 specifies which type of penetration regions should
    * be computed for <code>mesh1</code>
    * @param contactType how penetrating points should be determined
    * @return {@link ContactInfo} object containing the contours and regions
    */
   public ContactInfo findContoursAndRegions (
      PolygonalMesh mesh0, RegionType regions0,
      PolygonalMesh mesh1, RegionType regions1,
      VertexContactType contactType) {
      
      ArrayList<IntersectionContour> contours = findContours (mesh0, mesh1);
      return findRegions (
         contours, mesh0, regions0, mesh1, regions1, contactType);
   }

   ContactInfo findRegions (
      ArrayList<IntersectionContour> contours,
      PolygonalMesh mesh0, RegionType regions0,
      PolygonalMesh mesh1, RegionType regions1) {
      return findRegions (
         contours, mesh0, regions0, mesh1, regions1,
         VertexContactType.NEAREST_FACE);
   }

   ContactInfo findRegions (
      ArrayList<IntersectionContour> contours,
      PolygonalMesh mesh0, RegionType regions0,
      PolygonalMesh mesh1, RegionType regions1,
      VertexContactType contactType) {

      ContactInfo cinfo = new ContactInfo (mesh0, mesh1, contactType);
      cinfo.myContours = contours;
      cinfo.myRegions0 = null;
      cinfo.myRegionsType0 = regions0;
      cinfo.myRegions1 = null;
      cinfo.myRegionsType1 = regions1;

      if (regions0 != RegionType.NONE) {
         if (regionAddingDebug) {
            System.out.println ("Finding regions on mesh0");
         }
         cinfo.myRegions0 = new ArrayList<PenetrationRegion>();
         findPenetrationRegions (
            cinfo.myRegions0, contours, myMesh0, myMesh1, 
            regions0 == RegionType.OUTSIDE);

      }
      if (regions1 != RegionType.NONE) {
         if (regionAddingDebug) {
            System.out.println ("Finding regions on mesh1");
         }
         cinfo.myRegions1 = new ArrayList<PenetrationRegion>();
         findPenetrationRegions (
            cinfo.myRegions1, contours, myMesh1, myMesh0, 
            regions1 == RegionType.INSIDE);
      }
      return cinfo;
   }      


   private class VertexDistancePair {
      Vertex3d myVtx;
      double myDist;

      VertexDistancePair (Vertex3d vtx, double dist) {
         myVtx = vtx;
         myDist = dist;
      }
   }


   /**
    * Find the polyhedral boundary of the CSG (constructive solid geometry)
    * intersection of two meshes. The resulting mesh will be empty if
    * <code>mesh0</code> and <code>mesh1</code> do not intersect.
    *
    * @param mesh0 first intersecting mesh
    * @param mesh1 second intersecting mesh
    * @return mesh describing the intersection boundary, or <code>null</code>
    * if no such mesh exists.
    */
   public PolygonalMesh findIntersection (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      
      return createCSG (mesh0, RegionType.INSIDE, mesh1, RegionType.INSIDE);
   }

   /**
    * Find the polyhedral boundary of the CSG (constructive solid geometry)
    * union of two meshes.
    *
    * @param mesh0 first intersecting mesh
    * @param mesh1 second intersecting mesh
    * @return mesh describing the union boundary.
    */
   public PolygonalMesh findUnion (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      
      return createCSG (mesh0, RegionType.OUTSIDE, mesh1, RegionType.OUTSIDE);
   }

   /**
    * Find the polyhedral boundary of the CSG (constructive solid geometry)
    * difference of two meshes, given by
    * <pre>
    * mesh0 - mesh1
    * </pre>
    * The resulting mesh will be empty if
    * <code>mesh0</code> is entirely inside <code>mesh1</code>.
    *
    * @param mesh0 first intersecting mesh
    * @param mesh1 second intersecting mesh
    * @return mesh describing the difference boundary.
    */
    public PolygonalMesh findDifference01 (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      
      return createCSG (mesh0, RegionType.OUTSIDE, mesh1, RegionType.INSIDE);
   }

   /**
    * Find the polyhedral boundary of the CSG (constructive solid geometry)
    * difference of two meshes, given by
    * <pre>
    * mesh1 - mesh0
    * </pre>
    * The resulting mesh will be empty if
    * <code>mesh1</code> is entirely inside <code>mesh0</code>.
    *
    * @param mesh0 first intersecting mesh
    * @param mesh1 second intersecting mesh
    * @return mesh describing the difference boundary.
    */
   public PolygonalMesh findDifference10 (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      
      return createCSG (mesh0, RegionType.INSIDE, mesh1, RegionType.OUTSIDE);
   }
   
   /**
    * Find the polyhedral portion of {@code mesh0} that is <i>inside</i>
    * the intersection region between {@code mesh0} and {@code mesh1}.
    * The resulting mesh will be empty if the intersection results
    * in no closed intersection contours.
    * 
    * @param mesh0 first intersecting mesh
    * @param mesh1 second intersecting mesh
    * @return mesh describing the part of {@code mesh0} inside the intersection
    */
   public PolygonalMesh findMesh0Inside (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      return createCSG (mesh0, RegionType.INSIDE, mesh1, RegionType.NONE);
   }

   /**
    * Find the polyhedral portion of {@code mesh0} that is <i>outside</i>
    * the intersection region between {@code mesh0} and {@code mesh1}.
    * The resulting mesh will be empty if the intersection results
    * in no closed intersection contours.
    * 
    * @param mesh0 first intersecting mesh
    * @param mesh1 second intersecting mesh
    * @return mesh describing the part of {@code mesh0} outside the intersection
    */
   public PolygonalMesh findMesh0Outside (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      return createCSG (mesh0, RegionType.OUTSIDE, mesh1, RegionType.NONE);
   }

   /**
    * Find the polyhedral portion of {@code mesh1} that is <i>inside</i>
    * the intersection region between {@code mesh0} and {@code mesh1}.
    * The resulting mesh will be empty if the intersection results
    * in no closed intersection contours.
    * 
    * @param mesh0 first intersecting mesh
    * @param mesh1 second intersecting mesh
    * @return mesh describing the part of {@code mesh1} inside the intersection
    */
   public PolygonalMesh findMesh1Inside (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      return createCSG (mesh0, RegionType.NONE, mesh1, RegionType.INSIDE);
   }

   /**
    * Find the polyhedral portion of {@code mesh1} that is <i>outside</i>
    * the intersection region between {@code mesh0} and {@code mesh1}.
    * The resulting mesh will be empty if the intersection results
    * in no closed intersection contours.
    * 
    * @param mesh0 first intersecting mesh
    * @param mesh1 second intersecting mesh
    * @return mesh describing the part of {@code mesh1} outside the intersection
    */
   public PolygonalMesh findMesh1Outside (
      PolygonalMesh mesh0, PolygonalMesh mesh1) {
      return createCSG (mesh0, RegionType.NONE, mesh1, RegionType.OUTSIDE);
   }


   // ------------------------------------------------------------------
   // CSG mesh construction.
   //
   // The CSG mesh is built from the contours using exact topology only:
   //
   // - each intersection point (mip) becomes exactly one vertex, shared by
   //   the subdivided faces of both meshes, with no clustering or snapping;
   // - each face is subdivided combinatorially: its boundary carries the
   //   mips of its edges (sorted along the edge and shared with the
   //   neighboring face), contour segments lying in the face act as cuts,
   //   and the resulting sub-faces are extracted by walking half-edges;
   // - sub-faces are labeled inside or outside using the contour direction,
   //   and labels are propagated across uncut edge pieces. Contour-free
   //   mesh components are labeled using an inside/outside test;
   // - kept sub-faces are triangulated by an ear clipper that never fails,
   //   allowing degenerate triangles but avoiding duplicate edges.
   //
   // The only geometric decisions are: the nesting of contour loops that
   // lie entirely within one face, the angular order of cuts at a vertex
   // in the (degenerate) case where more than the expected number meet
   // there, and the choice of ears during triangulation. The result is
   // closed and manifold by construction (assuming closed, manifold inputs),
   // but may contain zero-length edges and zero-area triangles.
   // ------------------------------------------------------------------

   public static boolean csgDebug = false;
   public static boolean myUncrossMips = true;
   public static boolean csgCancelSheets = true;

   private String csgNodeStr (int gid, CsgBuilder bld) {
      IntersectionPoint mip = bld.myMips[gid];
      if (mip == null) {
         int m = gid < bld.myNumVtxs0 ? 0 : 1;
         int idx = m == 0 ? gid : gid - bld.myNumVtxs0;
         return "V"+m+"."+idx;
      }
      else {
         return "C"+getContourIndex(mip.contour)+"."+mip.contourIndex+
            (mip.isCoincident() ? "c" : "");
      }
   }

   /**
    * Debug: finds and prints a cycle in the region adjacency graph with odd
    * parity (i.e., crossing cuts an odd number of times).
    */
   private void printOddCycle (
      ArrayList<CsgRegion> regions, CsgBuilder bld) {
      HashMap<CsgRegion,Integer> color = new HashMap<>();
      HashMap<CsgRegion,CsgRegion> parent = new HashMap<>();
      HashMap<CsgRegion,Integer> ptype = new HashMap<>();
      for (CsgRegion r0 : regions) {
         if (color.containsKey (r0)) {
            continue;
         }
         ArrayDeque<CsgRegion> queue = new ArrayDeque<>();
         color.put (r0, 0);
         queue.add (r0);
         while (!queue.isEmpty()) {
            CsgRegion r = queue.poll();
            for (int k=0; k<r.adj.size(); k++) {
               CsgRegion a = r.adj.get(k);
               int c = color.get(r) ^ (r.adjFlip(k) ? 1 : 0);
               if (!color.containsKey (a)) {
                  color.put (a, c);
                  parent.put (a, r);
                  ptype.put (a, r.adjType(k));
                  queue.add (a);
               }
               else if (color.get(a) != c) {
                  System.out.println ("ODD CYCLE via type "+r.adjType(k));
                  ArrayList<CsgRegion> pr = new ArrayList<>();
                  for (CsgRegion q=r; q!=null; q=parent.get(q)) pr.add (q);
                  ArrayList<CsgRegion> pa = new ArrayList<>();
                  for (CsgRegion q=a; q!=null; q=parent.get(q)) pa.add (q);
                  // trim common tail
                  while (pr.size() > 1 && pa.size() > 1 &&
                         pr.get(pr.size()-2) == pa.get(pa.size()-2)) {
                     pr.remove (pr.size()-1);
                     pa.remove (pa.size()-1);
                  }
                  for (CsgRegion q : pr) {
                     System.out.println (
                        "  "+(parent.get(q)!=null && q!=pr.get(pr.size()-1) ? 
                              "t"+ptype.get(q) : "  ")+" "+regionStr(q,bld));
                  }
                  System.out.println ("  ----");
                  for (CsgRegion q : pa) {
                     System.out.println (
                        "  "+(parent.get(q)!=null && q!=pa.get(pa.size()-1) ? 
                              "t"+ptype.get(q) : "  ")+" "+regionStr(q,bld));
                  }
                  return;
               }
            }
         }
      }
   }

   private String regionStr (CsgRegion r, CsgBuilder bld) {
      StringBuilder sb = new StringBuilder();
      sb.append ("m"+r.meshNum+" f"+r.face.getIndex()+" [");
      if (r.outer != null) {
         for (int id : r.outer) {
            sb.append (" "+csgNodeStr(id,bld));
         }
      }
      sb.append (" ]");
      return sb.toString();
   }

   private void printCsgRegion (
      String msg, CsgRegion r, FaceGraph graph, ArrayList<Integer> darts,
      CsgBuilder bld) {
      System.out.println (
         msg+" mesh"+r.meshNum+" face "+r.face.getIndex()+
         " in="+r.seedIn+" out="+r.seedOut);
      for (int d : darts) {
         int t = graph.nodeId(graph.tail(d));
         int h = graph.nodeId(graph.head(d));
         String type = graph.isBoundaryDart(d) ? "B" : (d%2==0 ? "F" : "R");
         System.out.println (
            "  "+type+" "+csgNodeStr(t,bld)+" -> "+csgNodeStr(h,bld)+
            "  "+bld.myPos[t].toString("%12.8f"));
      }
   }

   // diagnostic counts for the most recent call to createCSGMesh
   public int csgNullSegmentFaces;  // contour segments with no face
   public int csgMissingMips;       // edge mips not on any contour
   public int csgLabelConflicts;    // inconsistent region labels
   public int csgMixedSeeds;        // regions with conflicting seeds
   public int csgMipSwaps;          // swaps made to uncross chords
   public int csgReconRemainingBad; // bad triangles left after recondition
   public int csgSheetClusters;     // sheet clusters removed
   public int csgChordCrossings;    // crossing chords within a face
   public int csgBadBoundaryDegree; // boundary mips without exactly 1 cut
   public int csgBadInteriorDegree; // interior mips without exactly 2 cuts
   public int csgSeedConflicts;     // seed constraints that conflict
   public int csgFlippedContours;   // contours whose orientation flipped
   public int[] csgAdjConflicts = new int[3]; // piece, cut, loop conflicts
   public int csgUnseededComponents;// components needing isInside()
   public int csgComplexFloating;   // non-simple floating components
   public int csgEarFallbacks;      // ears clipped that were not valid
   public int csgDuplicateEdges;    // ears/bridges creating duplicate edges
   public int csgWeldFallbacks;     // short-edge welds rejected

   // engine used for CSG meshes: "new" (winding levels; see CSGBuilder), the
   // default, or "old" (contours and region labels), from system property
   // csg.engine
   static boolean csgUseNewEngine =
      !System.getProperty ("csg.engine", "new").equals ("old");

   // if true, the new engine performs extra invariant checks, from system
   // property csg.check
   public static boolean csgCheck =
      !System.getProperty ("csg.check", "false").equals ("false");

   // new engine used for the most recent CSG mesh, if any
   CSGBuilder myLastCSG;

   /**
    * Number of exact predicate evaluations whose unperturbed value was
    * zero (so that the perturbation decided them) in the most recent CSG
    * mesh computed by the new engine, or 0 if there is none.
    */
   int csgNumDegenerate() {
      return myLastCSG != null ? myLastCSG.myPreds.numDegenerate : 0;
   }

   /**
    * Queries whether CSG meshes are computed by the new engine, based on
    * winding levels, or by the old engine, based on contours and region
    * labels. The new engine is the default; the old one can be selected
    * by setting the system property {@code csg.engine} to {@code old}, or
    * by calling {@link #setUseNewCSGEngine setUseNewCSGEngine(false)}.
    *
    * @return {@code true} if the new engine is used
    */
   public static boolean getUseNewCSGEngine() {
      return csgUseNewEngine;
   }

   /**
    * Sets whether CSG meshes are computed by the new engine. See {@link
    * #getUseNewCSGEngine}.
    *
    * @param enable if {@code true}, use the new engine
    */
   public static void setUseNewCSGEngine (boolean enable) {
      csgUseNewEngine = enable;
   }

   private void clearCSGCounts() {
      myLastCSG = null;
      csgNullSegmentFaces = 0;
      csgMissingMips = 0;
      csgLabelConflicts = 0;
      csgMixedSeeds = 0;
      csgMipSwaps = 0;
      csgReconRemainingBad = 0;
      csgSheetClusters = 0;
      csgChordCrossings = 0;
      csgBadBoundaryDegree = 0;
      csgBadInteriorDegree = 0;
      csgSeedConflicts = 0;
      csgFlippedContours = 0;
      csgAdjConflicts = new int[3];
      csgUnseededComponents = 0;
      csgComplexFloating = 0;
      csgEarFallbacks = 0;
      csgDuplicateEdges = 0;
      csgWeldFallbacks = 0;
   }

   public String csgCountsString() {
      if (myLastCSG != null) {
         return myLastCSG.countsString();
      }
      return
         "nullSegFaces=" + csgNullSegmentFaces +
         " missingMips=" + csgMissingMips +
         " labelConflicts=" + csgLabelConflicts +
         " (mixed=" + csgMixedSeeds + " piece=" + csgAdjConflicts[0] +
         " cut=" + csgAdjConflicts[1] + " loop=" + csgAdjConflicts[2] + 
         " seed=" + csgSeedConflicts + ")" +
         " flipped=" + csgFlippedContours +
         " crossings=" + csgChordCrossings + " swaps=" + csgMipSwaps +
         " badDegree=" + csgBadBoundaryDegree + "/" + csgBadInteriorDegree +
         " unseeded=" + csgUnseededComponents +
         " complexFloating=" + csgComplexFloating +
         " earFallbacks=" + csgEarFallbacks +
         " dupEdges=" + csgDuplicateEdges +
         " weldFallbacks=" + csgWeldFallbacks +
         " reconBad=" + csgReconRemainingBad +
         " sheets=" + csgSheetClusters;
   }

   private PolygonalMesh createCSG (
      PolygonalMesh mesh0, RegionType regions0,
      PolygonalMesh mesh1, RegionType regions1) {
      return createCSGX (mesh0, regions0, mesh1, regions1);
   }

   private PolygonalMesh createCSGX (
      PolygonalMesh mesh0, RegionType regions0,
      PolygonalMesh mesh1, RegionType regions1) {
      if (csgUseNewEngine) {
         setCSGMeshes (mesh0, mesh1);
         return createCSGMeshNew (regions0, regions1);
      }
      myTreeType = myCSGBVTreeType;
      try {
         findContours (mesh0, mesh1);
      }
      finally {
         myTreeType = BVTree.Type.DEFAULT;
      }
      return createCSGMesh (regions0, regions1);
   }


   /**
    * A region (sub-face) of a face, bounded by an outer cycle and possibly
    * containing holes formed by contour loops lying entirely within the
    * face.
    */
   private class CsgRegion {
      int meshNum;
      Face face;
      int[] outer;      // outer cycle of global vertex ids (CCW)
      ArrayList<int[]> fixedHoles;      // holes with known direction
      ArrayList<CsgLoop> loopHoles;    // floating loops forming holes
      CsgLoop innerOf; // non-null if region is the inside of a loop
      // for a patch of connected uncut faces: the faces, in which case
      // outer is null
      ArrayList<Face> patchFaces;
      boolean hasCuts;  // true if region is bounded by at least one cut
      int seedIn;       // number of cut darts indicating inside
      int seedOut;      // number of cut darts indicating outside
      int label = -1;   // 1 = inside other mesh, 0 = outside
      int ufIdx;        // index used for label solving
      ArrayList<CsgRegion> adj = new ArrayList<>(4);
      // for each adjacency: 2*type + (flip ? 1 : 0), where type is 0 for
      // piece, 1 for cut, 2 for loop
      int[] adjCodes = new int[4];

      boolean adjFlip (int k) {
         return (adjCodes[k] & 1) != 0;
      }

      int adjType (int k) {
         return adjCodes[k] >> 1;
      }

      private void addAdjCode (int code) {
         int n = adj.size()-1; // adj entry already added
         if (n == adjCodes.length) {
            adjCodes = Arrays.copyOf (adjCodes, 2*n);
         }
         adjCodes[n] = code;
      }

      CsgRegion (int meshNum, Face face) {
         this.meshNum = meshNum;
         this.face = face;
      }

      void addAdjacent (CsgRegion r, boolean flip, int type) {
         int code = 2*type + (flip ? 1 : 0);
         adj.add (r);
         addAdjCode (code);
         r.adj.add (this);
         r.addAdjCode (code);
      }

      void addLoopHole (CsgLoop loop) {
         if (loopHoles == null) {
            loopHoles = new ArrayList<>();
         }
         loopHoles.add (loop);
      }

      void addFixedHole (int[] hole) {
         if (fixedHoles == null) {
            fixedHoles = new ArrayList<>();
         }
         fixedHoles.add (hole);
      }

      int seed() {
         if (seedIn > seedOut) {
            return 1;
         }
         else if (seedOut > seedIn) {
            return 0;
         }
         else {
            return -1;
         }
      }
   }

   /**
    * A contour loop lying entirely within a single face. Its direction
    * relative to the face is determined after labeling.
    */
   private class CsgLoop {
      int[] fwd;          // vertex ids in contour order
      int contourIdx;     // contour forming the loop
      CsgRegion inner;   // region inside the loop
      CsgRegion parent;  // region containing the loop
      int[] innerCycle;   // cycle used for the inner region's boundary
      int[] holeCycle;    // cycle used for the parent region's hole
   }

   /**
    * Per-mesh/global state used while building a CSG mesh.
    */
   private class CsgBuilder {

      int myNumVtxs0;
      int myNumVtxs1;
      Point3d[] myPos;   // positions of all vertices, indexed by global id
      IdentityHashMap<IntersectionPoint,Integer> myMipIds =
         new IdentityHashMap<>();
      IntersectionPoint[] myMips; // mips indexed by global id
      ArrayList<CsgRegion> myRegions = new ArrayList<>();
      // cuts for each face, as {tailId, headId} pairs in contour order
      HashMap<Face,ArrayList<int[]>> myFaceCuts = new HashMap<>();
      // undirected edges present in the output mesh
      LongHashSet myEdgeSet; // allocated when kept regions are known
      // seed constraints: label(region) XOR flip(contour) = parity
      ArrayList<CsgRegion> mySeedRegions = new ArrayList<>();
      ArrayList<int[]> mySeeds = new ArrayList<>(); // {contourIdx, parity}

      void addSeed (CsgRegion r, int ci, int parity) {
         mySeedRegions.add (r);
         mySeeds.add (new int[] { ci, parity });
      }

      CsgBuilder (ArrayList<IntersectionContour> contours) {
         myNumVtxs0 = myMesh0.numVertices();
         myNumVtxs1 = myMesh1.numVertices();
         int nmips = 0;
         for (IntersectionContour c : contours) {
            nmips += c.size();
         }
         myPos = new Point3d[myNumVtxs0+myNumVtxs1+nmips];
         myMips = new IntersectionPoint[myPos.length];
         int id = 0;
         for (int i=0; i<myNumVtxs0; i++) {
            myPos[id++] = new Point3d(myMesh0.getVertex(i).getWorldPoint());
         }
         for (int i=0; i<myNumVtxs1; i++) {
            myPos[id++] = new Point3d(myMesh1.getVertex(i).getWorldPoint());
         }
         for (IntersectionContour c : contours) {
            for (IntersectionPoint mip : c) {
               myMipIds.put (mip, id);
               myMips[id] = mip;
               myPos[id++] = new Point3d(mip);
            }
         }
      }

      int vertexId (Vertex3d vtx, int meshNum) {
         return meshNum == 0 ? vtx.getIndex() : myNumVtxs0 + vtx.getIndex();
      }

      // contours ignored for the mesh currently being subdivided
      Set<IntersectionContour> mySkipped =
         Collections.newSetFromMap (new IdentityHashMap<>());

      int mipId (IntersectionPoint mip) {
         if (mySkipped.contains (mip.contour)) {
            return -1;
         }
         Integer id = myMipIds.get (mip);
         return id != null ? id : -1;
      }

      boolean isSkipped (IntersectionPoint mip) {
         return mySkipped.contains (mip.contour);
      }

      /**
       * Finds the cuts for each face of {@code mesh}. As with the original
       * CSG method, contours that do not divide {@code mesh} (open contours
       * not ending on open edges of {@code mesh} at both ends) are ignored
       * for that mesh.
       */
      void findFaceCuts (
         ArrayList<IntersectionContour> contours, PolygonalMesh mesh) {
         myFaceCuts.clear();
         mySkipped.clear();
         for (IntersectionContour c : contours) {
            if (!c.dividesMesh (mesh)) {
               mySkipped.add (c);
            }
         }
         for (int ci=0; ci<contours.size(); ci++) {
            IntersectionContour c = contours.get(ci);
            if (mySkipped.contains (c)) {
               continue;
            }
            int nsegs = c.isClosed() ? c.size() : c.size()-1;
            for (int k=0; k<nsegs; k++) {
               IntersectionPoint pa = c.get(k);
               IntersectionPoint pb = c.getWrapped(k+1);
               Face face = c.findSegmentFace (pa, pb, mesh);
               if (face == null) {
                  csgNullSegmentFaces++;
                  continue;
               }
               ArrayList<int[]> cuts = myFaceCuts.get (face);
               if (cuts == null) {
                  cuts = new ArrayList<>();
                  myFaceCuts.put (face, cuts);
               }
               cuts.add (new int[] { mipId(pa), mipId(pb), ci });
            }
         }
      }
   }

   private static long edgeKeyUndirected (int i0, int i1) {
      return Polygon3dTriangulator.edgeKey (i0, i1);
   }

   // odd constant used to scramble long dart keys, so that Long hash codes
   // spread well
   private static final long KEY_SCRAMBLE = 0x9E3779B97F4A7C15L;

   private static long dartKey (int tail, int head) {
      return ((((long)tail) << 32) | (head & 0xffffffffL))*KEY_SCRAMBLE;
   }

   private static int findRoot (int[] parent, int i) {
      while (parent[i] != i) {
         parent[i] = parent[parent[i]];
         i = parent[i];
      }
      return i;
   }

   /**
    * Plane frame of a face, with origin at the world origin, giving
    * in-plane coordinates.
    */
   private static final class FaceFrame {
      final RigidTransform3d TPW = new RigidTransform3d();

      FaceFrame (Face face) {
         this (face.getWorldNormal());
      }

      FaceFrame (Vector3d nrm) {
         Polygon3dTriangulator.computePlaneFrame (TPW, nrm, null);
      }

      double x (Vector3d p) {
         RotationMatrix3d R = TPW.R;
         return R.m00*p.x + R.m10*p.y + R.m20*p.z;
      }

      double y (Vector3d p) {
         RotationMatrix3d R = TPW.R;
         return R.m01*p.x + R.m11*p.y + R.m21*p.z;
      }
   }

   /**
    * Planar graph for subdividing a single face. Nodes are indexed locally;
    * edges are boundary pieces or cuts. Dart 2*e goes from edge tail to
    * head, and dart 2*e+1 goes the opposite way. The reverse darts of
    * boundary pieces lie outside the face and are not walked.
    */
   // shared empty cut dart list for face graph nodes without cuts; never
   // modified
   private static final ArrayList<Integer> NO_DARTS = new ArrayList<>(0);

   private class FaceGraph {
      Face myFace;
      int myMeshNum;
      FaceFrame myFrame;
      double[] myX, myY;        // 2D coordinates of nodes

      int[] myNodeIds = new int[8]; // global ids
      int myNumNodes;
      // global id -> node map, built only for larger graphs; smaller ones
      // are searched linearly
      HashMap<Integer,Integer> myNodeMap;
      int myNumBoundary;        // nodes [0,myNumBoundary) form the boundary
      // boundary node direction reference (direction of its face edge)
      ArrayList<Vector3d> myEdgeDirs = new ArrayList<>();

      ArrayList<int[]> myEdges = new ArrayList<>(); // {tail, head}
      ArrayList<Integer> myEdgeContour = new ArrayList<>(); // -1 if boundary
      int myNumBoundaryEdges;   // edges [0,myNumBoundaryEdges) are boundary
      // outgoing cut darts at each node, sorted by angle
      ArrayList<ArrayList<Integer>> myCutDarts = new ArrayList<>();
      double[] myDartAngles;

      int nodeId (int node) {
         return myNodeIds[node];
      }

      int addNode (int gid) {
         if (myNodeMap == null) {
            for (int i=0; i<myNumNodes; i++) {
               if (myNodeIds[i] == gid) {
                  return i;
               }
            }
         }
         else {
            Integer idx = myNodeMap.get (gid);
            if (idx != null) {
               return idx;
            }
         }
         int idx = myNumNodes;
         if (idx == myNodeIds.length) {
            myNodeIds = Arrays.copyOf (myNodeIds, 2*idx);
         }
         myNodeIds[myNumNodes++] = gid;
         if (myNodeMap != null) {
            myNodeMap.put (gid, idx);
         }
         else if (myNumNodes > 16) {
            myNodeMap = new HashMap<>();
            for (int i=0; i<myNumNodes; i++) {
               myNodeMap.put (myNodeIds[i], i);
            }
         }
         myCutDarts.add (NO_DARTS);
         return idx;
      }

      private void addCutDart (int node, int dart) {
         ArrayList<Integer> darts = myCutDarts.get(node);
         if (darts == NO_DARTS) {
            darts = new ArrayList<>(2);
            myCutDarts.set (node, darts);
         }
         darts.add (dart);
      }

      int tail (int dart) {
         int[] e = myEdges.get (dart/2);
         return (dart%2 == 0) ? e[0] : e[1];
      }

      int head (int dart) {
         int[] e = myEdges.get (dart/2);
         return (dart%2 == 0) ? e[1] : e[0];
      }

      boolean isBoundaryDart (int dart) {
         return dart/2 < myNumBoundaryEdges;
      }

      boolean isBoundaryNode (int node) {
         return node < myNumBoundary;
      }

      FaceGraph (
         Face face, int meshNum, CsgBuilder bld, ArrayList<int[]> cuts) {
         myFace = face;
         myMeshNum = meshNum;
         myFrame = new FaceFrame (face);

         // boundary nodes: vertices and edge mips, in CCW order
         HalfEdge he0 = face.firstHalfEdge();
         HalfEdge he = he0;
         do {
            Vector3d dir = new Vector3d();
            dir.sub (he.getHead().getWorldPoint(), he.getTail().getWorldPoint());
            addNode (bld.vertexId (he.getTail(), meshNum));
            myEdgeDirs.add (dir);
            EdgeInfo einfo = myEdgeInfos.get (he.getPrimary());
            if (einfo != null) {
               int nm = einfo.numMips();
               for (int k=0; k<nm; k++) {
                  IntersectionPoint mip =
                     einfo.getMip (he.isPrimary() ? k : nm-1-k);
                  int gid = bld.mipId (mip);
                  if (gid == -1) {
                     if (!bld.isSkipped (mip)) {
                        csgMissingMips++;
                     }
                     continue;
                  }
                  addNode (gid);
                  myEdgeDirs.add (dir);
               }
            }
            he = he.getNext();
         }
         while (he != he0);
         myNumBoundary = myNumNodes;
         for (int i=0; i<myNumBoundary; i++) {
            myEdges.add (new int[] { i, (i+1)%myNumBoundary });
            myEdgeContour.add (-1);
         }
         myNumBoundaryEdges = myEdges.size();
         // cut edges
         if (cuts != null) {
            for (int[] cut : cuts) {
               if (cut[0] == -1 || cut[1] == -1) {
                  continue;
               }
               int n0 = addNode (cut[0]);
               int n1 = addNode (cut[1]);
               int e = myEdges.size();
               myEdges.add (new int[] { n0, n1 });
               myEdgeContour.add (cut[2]);
               addCutDart (n0, 2*e);
               addCutDart (n1, 2*e+1);
            }
         }
         // 2D coordinates
         int nn = myNumNodes;
         myX = new double[nn];
         myY = new double[nn];
         for (int i=0; i<nn; i++) {
            Point3d p = bld.myPos[nodeId(i)];
            myX[i] = myFrame.x (p);
            myY[i] = myFrame.y (p);
         }
         sortCutDarts();
         for (int i=0; i<nn; i++) {
            int ncuts = myCutDarts.get(i).size();
            if (i < myNumBoundary) {
               if (bld.myMips[nodeId(i)] != null && ncuts != 1) {
                  csgBadBoundaryDegree++;
                  if (csgDebug) {
                     System.out.println (
                        "BAD BOUNDARY DEGREE "+ncuts+" mesh"+meshNum+
                        " face "+face.getIndex()+" node "+
                        csgNodeStr(nodeId(i),bld));
                  }
               }
            }
            else if (ncuts != 2) {
               csgBadInteriorDegree++;
               if (csgDebug) {
                  System.out.println (
                     "BAD INTERIOR DEGREE "+ncuts+" mesh"+meshNum+
                     " face "+face.getIndex()+" node "+
                     csgNodeStr(nodeId(i),bld));
               }
            }
         }
      }

      private double dartAngle (int dart, double refx, double refy) {
         int t = tail (dart);
         int h = head (dart);
         double dx = myX[h]-myX[t];
         double dy = myY[h]-myY[t];
         double cross = refx*dy - refy*dx;
         double dot = refx*dx + refy*dy;
         double ang = Math.atan2 (cross, dot);
         if (ang < -Math.PI/2) {
            ang += 2*Math.PI;
         }
         return ang;
      }

      /**
       * Sorts the outgoing cut darts at each node by angle. This only
       * matters at boundary nodes with more than one cut, or interior nodes
       * with more than two; otherwise the walk is purely combinatorial.
       */
      private void sortCutDarts() {
         myDartAngles = new double[2*myEdges.size()];
         for (int node=0; node<myCutDarts.size(); node++) {
            ArrayList<Integer> darts = myCutDarts.get(node);
            int ndarts = darts.size();
            boolean needSort =
               isBoundaryNode(node) ? ndarts > 1 : ndarts > 2;
            if (!needSort) {
               continue;
            }
            double refx, refy;
            if (isBoundaryNode(node)) {
               Vector3d dir = myEdgeDirs.get(node);
               refx = myFrame.x (dir);
               refy = myFrame.y (dir);
            }
            else {
               refx = 1;
               refy = 0;
            }
            for (int d : darts) {
               myDartAngles[d] = dartAngle (d, refx, refy);
            }
            Collections.sort (
               darts, (d0, d1) ->
               Double.compare (myDartAngles[d0], myDartAngles[d1]));
         }
      }

      /**
       * Returns the next dart around the face to the left of {@code dart}.
       */
      int nextDart (int dart) {
         int v = head (dart);
         ArrayList<Integer> cuts = myCutDarts.get(v);
         if (isBoundaryNode (v)) {
            int bfwd = 2*v; // boundary edge v is from node v to node v+1
            if (isBoundaryDart (dart)) {
               return cuts.isEmpty() ? bfwd : cuts.get(cuts.size()-1);
            }
            else {
               int i = cuts.indexOf (dart^1);
               return i > 0 ? cuts.get(i-1) : bfwd;
            }
         }
         else {
            int n = cuts.size();
            int i = cuts.indexOf (dart^1);
            return cuts.get ((i-1+n)%n);
         }
      }

      int[] cycleIds (ArrayList<Integer> darts) {
         int[] ids = new int[darts.size()];
         for (int k=0; k<ids.length; k++) {
            ids[k] = nodeId (tail (darts.get(k)));
         }
         return ids;
      }

      ArrayList<Integer> walk (int dart0, boolean[] visited) {
         ArrayList<Integer> darts = new ArrayList<>();
         int dart = dart0;
         do {
            if (visited[dart]) {
               // should not happen; prevents infinite loops
               break;
            }
            visited[dart] = true;
            darts.add (dart);
            dart = nextDart (dart);
         }
         while (dart != dart0);
         return darts;
      }

      double signedArea (int[] nodes) {
         double a = 0;
         for (int k=0; k<nodes.length; k++) {
            int i0 = nodes[k];
            int i1 = nodes[(k+1)%nodes.length];
            a += myX[i0]*myY[i1] - myX[i1]*myY[i0];
         }
         return a/2;
      }

      int[] cycleNodes (ArrayList<Integer> darts) {
         int[] nodes = new int[darts.size()];
         for (int k=0; k<nodes.length; k++) {
            nodes[k] = tail (darts.get(k));
         }
         return nodes;
      }

      boolean pointInPolygon (double px, double py, int[] nodes) {
         boolean inside = false;
         int n = nodes.length;
         for (int i=0, j=n-1; i<n; j=i++) {
            double xi = myX[nodes[i]], yi = myY[nodes[i]];
            double xj = myX[nodes[j]], yj = myY[nodes[j]];
            if ((yi > py) != (yj > py)) {
               double xc = xj + (py-yj)*(xi-xj)/(yi-yj);
               if (px < xc) {
                  inside = !inside;
               }
            }
         }
         return inside;
      }

      double distanceToPolygon (double px, double py, int[] nodes) {
         double dmin = Double.POSITIVE_INFINITY;
         int n = nodes.length;
         for (int i=0, j=n-1; i<n; j=i++) {
            double ax = myX[nodes[j]], ay = myY[nodes[j]];
            double bx = myX[nodes[i]], by = myY[nodes[i]];
            double dx = bx-ax, dy = by-ay;
            double len2 = dx*dx + dy*dy;
            double s = 0;
            if (len2 > 0) {
               s = ((px-ax)*dx + (py-ay)*dy)/len2;
               s = Math.max (0, Math.min (1, s));
            }
            double ex = ax + s*dx - px;
            double ey = ay + s*dy - py;
            dmin = Math.min (dmin, Math.sqrt (ex*ex + ey*ey));
         }
         return dmin;
      }
   }

   /**
    * Subdivides a face into regions, adding them to the builder. Returns
    * the regions created.
    */
   /**
    * Returns true if any edge of {@code face} has intersection points.
    */
   private boolean hasEdgeMips (Face face) {
      HalfEdge he0 = face.firstHalfEdge();
      HalfEdge he = he0;
      do {
         EdgeInfo einfo = myEdgeInfos.get (he.getPrimary());
         if (einfo != null && einfo.numMips() > 0) {
            return true;
         }
         he = he.getNext();
      }
      while (he != he0);
      return false;
   }

   /**
    * Returns the global ids of the vertices of a face.
    */
   private int[] faceVertexIds (Face face, int meshNum, CsgBuilder bld) {
      int nv = face.numVertices();
      int[] ids = new int[nv];
      HalfEdge he = face.firstHalfEdge();
      for (int k=0; k<nv; k++) {
         ids[k] = bld.vertexId (he.getTail(), meshNum);
         he = he.getNext();
      }
      return ids;
   }

   /**
    * Identifies the faces of {@code mesh} that are cut, i.e., that have
    * cuts or mips on their edges. All other faces are uncut.
    */
   private boolean[] findCutFaces (PolygonalMesh mesh, CsgBuilder bld) {
      boolean[] isCut = new boolean[mesh.numFaces()];
      for (Face face : bld.myFaceCuts.keySet()) {
         isCut[face.getIndex()] = true;
      }
      for (Map.Entry<HalfEdge,EdgeInfo> entry : myEdgeInfos.entrySet()) {
         HalfEdge he = entry.getKey();
         if (entry.getValue().numMips() > 0 && edgeOnMesh (he, mesh)) {
            isCut[he.getFace().getIndex()] = true;
            if (he.opposite != null) {
               isCut[he.opposite.getFace().getIndex()] = true;
            }
         }
      }
      return isCut;
   }

   /**
    * Creates a region for each patch of connected uncut faces of {@code
    * mesh}. All faces of a patch have the same label, as do regions sharing
    * an uncut edge, and so the patch is equivalent to a set of single-face
    * regions, but is much cheaper to create, label and output. Patches are
    * made adjacent to the regions of cut faces with which they share edges,
    * via {@code pieceMap}.
    */
   private void addUncutPatches (
      PolygonalMesh mesh, int meshNum, boolean[] isCut, CsgBuilder bld,
      LongHashMap<CsgRegion> pieceMap) {

      int nf = mesh.numFaces();
      int[] parent = new int[nf];
      for (int i=0; i<nf; i++) {
         parent[i] = i;
      }
      for (int fi=0; fi<nf; fi++) {
         if (isCut[fi]) {
            continue;
         }
         HalfEdge he0 = mesh.getFace(fi).firstHalfEdge();
         HalfEdge he = he0;
         do {
            if (he.opposite != null) {
               int fj = he.opposite.getFace().getIndex();
               if (!isCut[fj]) {
                  int ri = findRoot (parent, fi);
                  int rj = findRoot (parent, fj);
                  if (ri != rj) {
                     parent[Math.max(ri,rj)] = Math.min(ri,rj);
                  }
               }
            }
            he = he.getNext();
         }
         while (he != he0);
      }
      CsgRegion[] patches = new CsgRegion[nf];
      for (int fi=0; fi<nf; fi++) {
         if (isCut[fi]) {
            continue;
         }
         Face face = mesh.getFace(fi);
         int root = findRoot (parent, fi);
         CsgRegion r = patches[root];
         if (r == null) {
            r = new CsgRegion (meshNum, face);
            r.patchFaces = new ArrayList<>();
            patches[root] = r;
            bld.myRegions.add (r);
         }
         r.patchFaces.add (face);
         // adjacency with regions of cut faces (or other meshes' faces, for
         // non-manifold or open edges), via edges not shared with uncut faces
         HalfEdge he0 = face.firstHalfEdge();
         HalfEdge he = he0;
         do {
            if (he.opposite == null ||
                isCut[he.opposite.getFace().getIndex()]) {
               int t = bld.vertexId (he.getTail(), meshNum);
               int h = bld.vertexId (he.getHead(), meshNum);
               CsgRegion nbr = pieceMap.remove (dartKey (h, t));
               if (nbr != null) {
                  r.addAdjacent (nbr, /*flip=*/false, 0);
               }
               else {
                  pieceMap.put (dartKey (t, h), r);
               }
            }
            he = he.getNext();
         }
         while (he != he0);
      }
   }

   private void subdivideFace (
      Face face, int meshNum, CsgBuilder bld,
      LongHashMap<CsgRegion> pieceMap) {

      ArrayList<int[]> cuts = bld.myFaceCuts.get (face);
      FaceGraph graph = new FaceGraph (face, meshNum, bld, cuts);
      checkChordCrossings (graph, bld);
      int ndarts = 2*graph.myEdges.size();
      boolean[] visited = new boolean[ndarts];
      for (int e=0; e<graph.myNumBoundaryEdges; e++) {
         visited[2*e+1] = true; // exterior darts
      }
      // region using each cut dart
      CsgRegion[] dartRegion = new CsgRegion[ndarts];
      // left label for forward cut darts
      int leftLabel = (meshNum == 0 ? 1 : 0);

      // boundary-connected regions
      ArrayList<CsgRegion> bregions = new ArrayList<>();
      ArrayList<int[]> bnodes = new ArrayList<>();
      for (int e=0; e<graph.myNumBoundaryEdges; e++) {
         if (!visited[2*e]) {
            ArrayList<Integer> darts = graph.walk (2*e, visited);
            CsgRegion r = new CsgRegion (meshNum, face);
            r.outer = graph.cycleIds (darts);
            for (int d : darts) {
               if (graph.isBoundaryDart (d)) {
                  int t = graph.nodeId(graph.tail(d));
                  int h = graph.nodeId(graph.head(d));
                  CsgRegion nbr = pieceMap.remove (dartKey (h, t));
                  if (nbr != null) {
                     r.addAdjacent (nbr, /*flip=*/false, 0);
                  }
                  else {
                     pieceMap.put (dartKey (t, h), r);
                  }
               }
               else {
                  r.hasCuts = true;
                  dartRegion[d] = r;
                  addCutSeed (r, d, graph, leftLabel, bld);
               }
            }
            bregions.add (r);
            bnodes.add (graph.cycleNodes (darts));
            bld.myRegions.add (r);
            if (r.seedIn > 0 && r.seedOut > 0) {
               csgMixedSeeds++;
            }
            if (csgDebug && r.seedIn > 0 && r.seedOut > 0) {
               printCsgRegion ("MIXED", r, graph, darts, bld);
            }
         }
      }
      // floating components: remaining unvisited cut darts
      ArrayList<CsgLoop> loops = new ArrayList<>();
      ArrayList<int[]> loopNodes = new ArrayList<>();
      for (int d0=0; d0<ndarts; d0++) {
         if (visited[d0]) {
            continue;
         }
         // walk the forward direction first
         int d = (d0%2 == 0) ? d0 : d0^1;
         if (visited[d]) {
            d = d0;
         }
         ArrayList<Integer> darts = graph.walk (d, visited);
         // check if this is a simple loop of forward darts whose reverse is
         // unvisited
         boolean simple = true;
         for (int dd : darts) {
            if (visited[dd^1] ||
                graph.myCutDarts.get(graph.head(dd)).size() != 2 ||
                graph.isBoundaryNode(graph.head(dd))) {
               simple = false;
               break;
            }
         }
         ArrayList<Integer> rdarts = null;
         if (simple) {
            rdarts = graph.walk (darts.get(0)^1, visited);
            if (rdarts.size() != darts.size()) {
               simple = false;
            }
         }
         if (simple) {
            CsgLoop loop = new CsgLoop();
            int[] ids = graph.cycleIds (darts);
            if (darts.get(0)%2 != 0) {
               // walked backward; reverse to get contour order
               reverse (ids);
            }
            loop.fwd = ids;
            loop.contourIdx = graph.myEdgeContour.get(darts.get(0)/2);
            CsgRegion inner = new CsgRegion (meshNum, face);
            inner.innerOf = loop;
            inner.hasCuts = true;
            loop.inner = inner;
            loops.add (loop);
            loopNodes.add (graph.cycleNodes (darts));
            bld.myRegions.add (inner);
         }
         else {
            // Complex floating component (not expected). Walk all faces;
            // the one with the most negative area is a hole in the
            // containing region, and the others are seeded regions.
            csgComplexFloating++;
            ArrayList<ArrayList<Integer>> faces = new ArrayList<>();
            faces.add (darts);
            if (rdarts != null) {
               faces.add (rdarts);
            }
            boolean added = true;
            while (added) {
               added = false;
               for (ArrayList<Integer> f : new ArrayList<>(faces)) {
                  for (int dd : f) {
                     if (!visited[dd^1]) {
                        faces.add (graph.walk (dd^1, visited));
                        added = true;
                     }
                  }
               }
            }
            int imin = 0;
            double amin = Double.POSITIVE_INFINITY;
            for (int i=0; i<faces.size(); i++) {
               double a = graph.signedArea (graph.cycleNodes (faces.get(i)));
               if (a < amin) {
                  amin = a;
                  imin = i;
               }
            }
            for (int i=0; i<faces.size(); i++) {
               ArrayList<Integer> f = faces.get(i);
               if (i == imin) {
                  // add as fixed hole to the first boundary region
                  // containing it
                  int[] nodes = graph.cycleNodes (f);
                  CsgRegion container = findContainer (
                     graph, nodes, bregions, bnodes);
                  container.addFixedHole (graph.cycleIds (f));
               }
               else {
                  CsgRegion r = new CsgRegion (meshNum, face);
                  r.outer = graph.cycleIds (f);
                  r.hasCuts = true;
                  for (int dd : f) {
                     dartRegion[dd] = r;
                     addCutSeed (r, dd, graph, leftLabel, bld);
                  }
                  bld.myRegions.add (r);
               }
            }
         }
      }
      // nesting of simple floating loops
      int nloops = loops.size();
      if (nloops > 0) {
         int[][] contains = new int[nloops][];
         ArrayList<ArrayList<Integer>> containers = new ArrayList<>();
         for (int i=0; i<nloops; i++) {
            int[] nodes = loopNodes.get(i);
            double px = graph.myX[nodes[0]];
            double py = graph.myY[nodes[0]];
            ArrayList<Integer> clist = new ArrayList<>();
            for (int j=0; j<nloops; j++) {
               if (j != i && graph.pointInPolygon (px, py, loopNodes.get(j))) {
                  clist.add (j);
               }
            }
            containers.add (clist);
         }
         for (int i=0; i<nloops; i++) {
            CsgLoop loop = loops.get(i);
            ArrayList<Integer> clist = containers.get(i);
            int parent = -1;
            int maxDepth = -1;
            for (int j : clist) {
               if (containers.get(j).size() > maxDepth) {
                  maxDepth = containers.get(j).size();
                  parent = j;
               }
            }
            if (parent != -1) {
               loop.parent = loops.get(parent).inner;
            }
            else {
               loop.parent = findContainer (
                  graph, loopNodes.get(i), bregions, bnodes);
            }
            loop.parent.addLoopHole (loop);
            loop.inner.addAdjacent (loop.parent, /*flip=*/true, 2);
         }
      }
      // adjacency across cuts
      for (int e=graph.myNumBoundaryEdges; e<graph.myEdges.size(); e++) {
         CsgRegion r0 = dartRegion[2*e];
         CsgRegion r1 = dartRegion[2*e+1];
         if (r0 != null && r1 != null && r0 != r1) {
            r0.addAdjacent (r1, /*flip=*/true, 1);
         }
      }
   }

   /**
    * Records the seed constraint implied by a region using a cut dart: the
    * region is to the left of the dart, and so for mesh0 (mesh1) it is
    * inside (outside) the other mesh if the dart is in the contour
    * direction, unless the contour's orientation is flipped.
    */
   private void addCutSeed (
      CsgRegion r, int dart, FaceGraph graph, int leftLabel,
      CsgBuilder bld) {
      int rev = dart%2;
      if ((rev == 0) == (leftLabel == 1)) {
         r.seedIn++;
      }
      else {
         r.seedOut++;
      }
      bld.addSeed (r, graph.myEdgeContour.get(dart/2), leftLabel ^ rev);
   }

   /**
    * Diagnostic: finds the chords (cut paths between boundary nodes) of a
    * face graph and counts pairs that cross with respect to the cyclic
    * boundary order, which indicates that the mip order along an edge is
    * inconsistent with the contours.
    */
   private void checkChordCrossings (FaceGraph graph, CsgBuilder bld) {
      int nb = graph.myNumBoundary;
      ArrayList<int[]> chords = new ArrayList<>();
      for (int v=0; v<nb; v++) {
         for (int d : graph.myCutDarts.get(v)) {
            // follow the path from v
            int dart = d;
            int cnt = 0;
            while (!graph.isBoundaryNode (graph.head(dart)) &&
                   cnt++ < graph.myEdges.size()) {
               int h = graph.head (dart);
               ArrayList<Integer> cds = graph.myCutDarts.get(h);
               if (cds.size() != 2) break;
               dart = (cds.get(0) == (dart^1)) ? cds.get(1) : cds.get(0);
            }
            int w = graph.head (dart);
            if (graph.isBoundaryNode(w) && v < w) {
               chords.add (new int[] { v, w, d%2 });
            }
         }
      }
      for (int i=0; i<chords.size(); i++) {
         int a = chords.get(i)[0], b = chords.get(i)[1];
         for (int j=i+1; j<chords.size(); j++) {
            int c = chords.get(j)[0], d = chords.get(j)[1];
            boolean cin = (c > a && c < b);
            boolean din = (d > a && d < b);
            boolean shared = (c==a || c==b || d==a || d==b);
            if (!shared && cin != din) {
               csgChordCrossings++;
               if (csgDebug) {
                  System.out.println (
                     "CHORD CROSSING mesh"+graph.myMeshNum+" face "+
                     graph.myFace.getIndex()+" nb="+nb+": "+
                     a+"-"+b+" ("+chordStr(graph,a,b,bld)+") vs "+
                     c+"-"+d+" ("+chordStr(graph,c,d,bld)+")");
                  for (int k=0; k<nb; k++) {
                     int gid = graph.nodeId(k);
                     IntersectionPoint mip = bld.myMips[gid];
                     String extra = "";
                     if (mip != null) {
                        extra = " E"+mip.edge.vertexStr()+" F"+
                           mip.face.getIndex()+" code="+
                           Integer.toHexString(mip.intersectionCode);
                     }
                     System.out.println (
                        "   "+k+" "+csgNodeStr(gid,bld)+" "+
                        bld.myPos[gid].toString("%20.16f")+extra);
                  }
               }
            }
         }
      }
   }

   private String chordStr (FaceGraph g, int a, int b, CsgBuilder bld) {
      return csgNodeStr (g.nodeId(a), bld) + "," +
         csgNodeStr (g.nodeId(b), bld);
   }

   /**
    * Finds the chords of a face: maximal paths of cuts that start and end
    * at mips on the face's boundary. Returned as pairs of global ids.
    */
   private ArrayList<int[]> findFaceChords (
      Face face, PolygonalMesh mesh, CsgBuilder bld) {
      ArrayList<int[]> chords = new ArrayList<>();
      ArrayList<int[]> cuts = bld.myFaceCuts.get (face);
      if (cuts == null) {
         return chords;
      }
      HashMap<Integer,Integer> next = new HashMap<>();
      for (int[] cut : cuts) {
         if (cut[0] != -1 && cut[1] != -1) {
            next.put (cut[0], cut[1]);
         }
      }
      for (int[] cut : cuts) {
         int a = cut[0];
         if (a == -1 || !edgeOnMesh (bld.myMips[a].edge, mesh)) {
            continue;
         }
         int b = cut[1];
         int cnt = 0;
         while (b != -1 && !edgeOnMesh (bld.myMips[b].edge, mesh) &&
                cnt++ < cuts.size()) {
            Integer nb = next.get (b);
            b = (nb != null ? nb : -1);
         }
         if (b != -1 && edgeOnMesh (bld.myMips[b].edge, mesh)) {
            chords.add (new int[] { a, b });
         }
      }
      return chords;
   }

   /**
    * Counts the pairs of chords of a face that cross with respect to the
    * cyclic order of the face's boundary.
    */
   private int countChordCrossings (
      Face face, ArrayList<int[]> chords, CsgBuilder bld) {
      if (chords.size() < 2) {
         return 0;
      }
      HashMap<Integer,Integer> pos = new HashMap<>();
      int k = 0;
      HalfEdge he0 = face.firstHalfEdge();
      HalfEdge he = he0;
      do {
         k++; // for the tail vertex
         EdgeInfo einfo = myEdgeInfos.get (he.getPrimary());
         if (einfo != null) {
            int nm = einfo.numMips();
            for (int i=0; i<nm; i++) {
               IntersectionPoint mip =
                  einfo.getMip (he.isPrimary() ? i : nm-1-i);
               if (!bld.isSkipped (mip)) {
                  pos.put (bld.mipId (mip), k++);
               }
            }
         }
         he = he.getNext();
      }
      while (he != he0);
      int ncross = 0;
      for (int i=0; i<chords.size(); i++) {
         int a = pos.get (chords.get(i)[0]);
         int b = pos.get (chords.get(i)[1]);
         if (a > b) {
            int tmp = a; a = b; b = tmp;
         }
         for (int j=i+1; j<chords.size(); j++) {
            int c = pos.get (chords.get(j)[0]);
            int d = pos.get (chords.get(j)[1]);
            boolean cin = (c > a && c < b);
            boolean din = (d > a && d < b);
            if (cin != din && c != a && c != b && d != a && d != b) {
               ncross++;
            }
         }
      }
      return ncross;
   }

   /**
    * Reorders mips along edges to remove chord crossings. The order of
    * mips that are within a small distance of each other along an edge is
    * not reliably determined numerically, and so adjacent pairs of such
    * mips are swapped whenever this reduces the number of chord crossings
    * in the two faces adjacent to the edge.
    */
   private void uncrossEdgeMips (PolygonalMesh mesh, CsgBuilder bld) {
      double tieTol = 10*myPositionTol;
      HashMap<Face,ArrayList<int[]>> faceChords = new HashMap<>();
      HashMap<Face,Integer> faceCrossings = new HashMap<>();
      ArrayDeque<Face> queue = new ArrayDeque<>();
      for (Face face : bld.myFaceCuts.keySet()) {
         ArrayList<int[]> chords = findFaceChords (face, mesh, bld);
         faceChords.put (face, chords);
         int ncross = countChordCrossings (face, chords, bld);
         faceCrossings.put (face, ncross);
         if (ncross > 0) {
            queue.add (face);
         }
      }
      LongHashSet swappedPairs = new LongHashSet();
      int maxIters = 100*(queue.size()+1);
      int iter = 0;
      while (!queue.isEmpty() && iter++ < maxIters) {
         Face face = queue.poll();
         if (faceCrossings.get(face) == 0) {
            continue;
         }
         boolean improved = false;
         HalfEdge he0 = face.firstHalfEdge();
         HalfEdge he = he0;
         do {
            EdgeInfo einfo = myEdgeInfos.get (he.getPrimary());
            Face oface = he.opposite != null ? he.opposite.getFace() : null;
            if (einfo != null) {
               for (int i=0; i<einfo.numMips()-1 && !improved; i++) {
                  IntersectionPoint p0 = einfo.getMip(i);
                  IntersectionPoint p1 = einfo.getMip(i+1);
                  if (p0.distance (p1) > tieTol) {
                     continue;
                  }
                  int before = faceCrossings.get(face);
                  if (oface != null && faceCrossings.containsKey(oface)) {
                     before += faceCrossings.get(oface);
                  }
                  swapMips (einfo, i);
                  int nf = countChordCrossings (
                     face, faceChords.get(face), bld);
                  int no = 0;
                  if (oface != null && faceChords.containsKey(oface)) {
                     no = countChordCrossings (
                        oface, faceChords.get(oface), bld);
                  }
                  if (csgDebug) {
                     System.out.println (
                        "SWAP TRY face "+face.getIndex()+" oface "+
                        (oface!=null ? oface.getIndex() : -1)+" "+
                        csgNodeStr(bld.mipId(p0),bld)+","+
                        csgNodeStr(bld.mipId(p1),bld)+
                        " before="+before+" after="+nf+"+"+no);
                  }
                  long pairKey = edgeKeyUndirected (
                     bld.mipId(p0), bld.mipId(p1));
                  // Accept swaps that reduce the total number of crossings,
                  // or that move crossings from this face into the
                  // opposite face (so they can be resolved there, as
                  // around a vertex fan). Each pair is swapped at most once
                  // by a neutral move, to ensure termination.
                  boolean accept = (nf + no < before);
                  if (!accept && nf + no == before &&
                      nf < faceCrossings.get(face) &&
                      !swappedPairs.contains (pairKey)) {
                     accept = true;
                  }
                  if (accept) {
                     swappedPairs.add (pairKey);
                     faceCrossings.put (face, nf);
                     if (oface != null && faceChords.containsKey(oface)) {
                        faceCrossings.put (oface, no);
                        if (no > 0) {
                           queue.add (oface);
                        }
                     }
                     csgMipSwaps++;
                     improved = true;
                  }
                  else {
                     swapMips (einfo, i); // undo
                  }
               }
            }
            he = he.getNext();
         }
         while (he != he0 && !improved);
         if (improved && faceCrossings.get(face) > 0) {
            queue.add (face);
         }
      }
   }

   private void swapMips (EdgeInfo einfo, int i) {
      EdgeInfo.PointData tmp = einfo.myMips[i];
      einfo.myMips[i] = einfo.myMips[i+1];
      einfo.myMips[i+1] = tmp;
   }

   private static void reverse (int[] ids) {
      for (int i=0, j=ids.length-1; i<j; i++, j--) {
         int tmp = ids[i]; ids[i] = ids[j]; ids[j] = tmp;
      }
   }

   private static int[] reversed (int[] ids) {
      int[] rev = Arrays.copyOf (ids, ids.length);
      reverse (rev);
      return rev;
   }

   /**
    * Finds the boundary-connected region of a face that contains a cycle
    * of nodes, using the first node as a test point.
    */
   private CsgRegion findContainer (
      FaceGraph graph, int[] nodes,
      ArrayList<CsgRegion> bregions, ArrayList<int[]> bnodes) {
      if (bregions.size() == 1) {
         return bregions.get(0);
      }
      double px = graph.myX[nodes[0]];
      double py = graph.myY[nodes[0]];
      for (int k=0; k<bregions.size(); k++) {
         if (graph.pointInPolygon (px, py, bnodes.get(k))) {
            return bregions.get(k);
         }
      }
      int kmin = 0;
      double dmin = Double.POSITIVE_INFINITY;
      for (int k=0; k<bregions.size(); k++) {
         double d = graph.distanceToPolygon (px, py, bnodes.get(k));
         if (d < dmin) {
            dmin = d;
            kmin = k;
         }
      }
      return bregions.get(kmin);
   }

   /**
    * Union-find with parity, used to solve the XOR constraints that relate
    * region labels and contour orientation flips.
    */
   private static class ParityUnionFind {
      int[] myParent;
      int[] myParity; // parity relative to parent
      int[] myRank;

      ParityUnionFind (int n) {
         myParent = new int[n];
         myParity = new int[n];
         myRank = new int[n];
         for (int i=0; i<n; i++) {
            myParent[i] = i;
         }
      }

      int find (int i) {
         int root = i;
         int p = 0;
         while (myParent[root] != root) {
            p ^= myParity[root];
            root = myParent[root];
         }
         // path compression
         int cur = i;
         int pcur = p;
         while (myParent[cur] != root) {
            int next = myParent[cur];
            int pnext = pcur ^ myParity[cur];
            myParent[cur] = root;
            myParity[cur] = pcur;
            cur = next;
            pcur = pnext;
         }
         return root;
      }

      int parity (int i) {
         find (i);
         return myParent[i] == i ? 0 : myParity[i];
      }

      /**
       * Requires value(i) XOR value(j) = p. Returns false if this
       * conflicts with existing constraints.
       */
      boolean union (int i, int j, int p) {
         int ri = find (i);
         int pi = parity (i);
         int rj = find (j);
         int pj = parity (j);
         if (ri == rj) {
            return (pi ^ pj) == p;
         }
         if (myRank[ri] < myRank[rj]) {
            int tmp = ri; ri = rj; rj = tmp;
         }
         myParent[rj] = ri;
         myParity[rj] = pi ^ pj ^ p;
         if (myRank[ri] == myRank[rj]) {
            myRank[ri]++;
         }
         return true;
      }
   }

   /**
    * Computes, for each contour, a signed weight indicating how strongly
    * the geometry supports its current orientation: positive values
    * support it, and negative values support flipping it. The weight is
    * the sum over all segments of n0 . (n1 x (pb - pa)), where n0 and n1
    * are the normals of the segment faces on mesh0 and mesh1.
    */
   private double[] contourOrientationWeights (
      ArrayList<IntersectionContour> contours) {
      double[] weights = new double[contours.size()];
      Vector3d dir = new Vector3d();
      Vector3d xprod = new Vector3d();
      for (int ci=0; ci<contours.size(); ci++) {
         IntersectionContour c = contours.get(ci);
         int nsegs = c.isClosed() ? c.size() : c.size()-1;
         double w = 0;
         for (int k=0; k<nsegs; k++) {
            IntersectionPoint pa = c.get(k);
            IntersectionPoint pb = c.getWrapped(k+1);
            Face face0 = c.findSegmentFace (pa, pb, myMesh0);
            Face face1 = c.findSegmentFace (pa, pb, myMesh1);
            if (face0 != null && face1 != null) {
               dir.sub (pb, pa);
               xprod.cross (face1.getWorldNormal(), dir);
               w += face0.getWorldNormal().dot (xprod);
            }
         }
         weights[ci] = w;
      }
      return weights;
   }

   /**
    * Labels all regions (of both meshes) as inside (1) or outside (0) the
    * other mesh, and determines the orientation flip for each contour, by
    * solving the XOR constraints implied by the topology: regions sharing
    * an uncut edge piece have equal labels, the inside of a floating loop
    * has the opposite label to its container, and a region using a cut
    * dart has a label determined by the dart direction and the contour
    * flip. Each connected component of the constraints leaves one free
    * bit, which is chosen by a vote weighted by the geometric support for
    * each contour's orientation, or, for components with no contours, by
    * an inside test.
    */
   // label for regions omitted from the output regardless of region type
   private static final int OMIT_LABEL = -2;

   private int[] solveLabels (CsgBuilder bld) {
      ArrayList<CsgRegion> regions = bld.myRegions;
      int nr = regions.size();
      int nc = myContours.size();
      for (int i=0; i<nr; i++) {
         regions.get(i).ufIdx = i;
      }
      if (csgDebug) {
         printOddCycle (regions, bld);
      }
      ParityUnionFind uf = new ParityUnionFind (nr+nc);
      for (CsgRegion r : regions) {
         for (int k=0; k<r.adj.size(); k++) {
            CsgRegion a = r.adj.get(k);
            if (a.ufIdx < r.ufIdx) {
               continue; // each adjacency is stored twice
            }
            if (!uf.union (r.ufIdx, a.ufIdx, r.adjFlip(k) ? 1 : 0)) {
               if (csgDebug) {
                  System.out.println (
                     "ADJ CONFLICT type "+r.adjType(k)+": "+
                     regionStr(r,bld)+" | "+regionStr(a,bld));
               }
               csgLabelConflicts++;
               csgAdjConflicts[r.adjType(k)]++;
            }
         }
      }
      for (int k=0; k<bld.mySeeds.size(); k++) {
         CsgRegion r = bld.mySeedRegions.get(k);
         int[] seed = bld.mySeeds.get(k);
         if (!uf.union (r.ufIdx, nr+seed[0], seed[1])) {
            if (csgDebug && csgSeedConflicts < 5) {
               System.out.println (
                  "SEED CONFLICT contour "+seed[0]+" parity "+seed[1]+": "+
                  regionStr(r,bld));
            }
            csgLabelConflicts++;
            csgSeedConflicts++;
         }
      }
      // choose the free bit for each component
      double[] weights = contourOrientationWeights (myContours);
      double[] score = new double[nr+nc];
      boolean[] hasContour = new boolean[nr+nc];
      for (int ci=0; ci<nc; ci++) {
         int root = uf.find (nr+ci);
         int p = uf.parity (nr+ci);
         score[root] += (p == 0 ? weights[ci] : -weights[ci]);
         hasContour[root] = true;
      }
      int[] rootVal = new int[nr+nc];
      Arrays.fill (rootVal, -1);
      for (int i=0; i<nr+nc; i++) {
         if (uf.find(i) == i && hasContour[i]) {
            rootVal[i] = (score[i] >= 0 ? 0 : 1);
         }
      }
      // contour-free components: use an inside test on an uncut region
      HashMap<Integer,CsgRegion> testRegions = new HashMap<>();
      for (CsgRegion r : regions) {
         int root = uf.find (r.ufIdx);
         if (rootVal[root] == -1) {
            CsgRegion test = testRegions.get (root);
            if (test == null ||
                (test.hasCuts || test.innerOf != null ||
                 test.loopHoles != null || test.fixedHoles != null)) {
               testRegions.put (root, r);
            }
         }
      }
      // floating loops in contour-free components, used to label them
      // when the other mesh is open
      HashMap<Integer,CsgRegion> loopRegions = new HashMap<>();
      for (CsgRegion r : regions) {
         int root = uf.find (r.ufIdx);
         if (rootVal[root] == -1 && r.innerOf != null) {
            loopRegions.putIfAbsent (root, r);
         }
      }
      for (Integer root : testRegions.keySet()) {
         csgUnseededComponents++;
         CsgRegion test = testRegions.get (root);
         PolygonalMesh other = getMesh (1-test.meshNum);
         CsgRegion lr = loopRegions.get (root);
         if (!other.isClosed() && lr != null) {
            // isFaceInside() is always false for an open mesh. Instead, use
            // the orientation of a floating loop: its inner region is to
            // the left of the contour if the loop is counterclockwise.
            CsgLoop loop = lr.innerOf;
            int leftLabel = (lr.meshNum == 0 ? 1 : 0);
            int croot = uf.find (nr+loop.contourIdx);
            int flip = uf.parity (nr+loop.contourIdx) ^ rootVal[croot];
            double area = signedArea (loop.fwd, new FaceFrame (lr.face), bld.myPos);
            int label = leftLabel ^ flip ^ (area > 0 ? 0 : 1);
            rootVal[root] = label ^ uf.parity (lr.ufIdx);
         }
         else if (!other.isClosed() && nc > 0) {
            // inside/outside is undefined. As with the original CSG
            // method, which only kept faces in regions bounded by
            // contours, omit the component
            rootVal[root] = OMIT_LABEL;
         }
         else {
            int label = isFaceInside (test.face, other) ? 1 : 0;
            rootVal[root] = label ^ uf.parity (test.ufIdx);
         }
      }
      for (CsgRegion r : regions) {
         int root = uf.find (r.ufIdx);
         if (rootVal[root] == OMIT_LABEL) {
            r.label = OMIT_LABEL;
         }
         else {
            r.label = uf.parity (r.ufIdx) ^ rootVal[root];
         }
      }
      int[] flips = new int[nc];
      for (int ci=0; ci<nc; ci++) {
         int root = uf.find (nr+ci);
         flips[ci] = uf.parity (nr+ci) ^ rootVal[root];
         if (flips[ci] != 0) {
            csgFlippedContours++;
         }
      }
      return flips;
   }

   private boolean isFaceInside (Face face, PolygonalMesh mesh) {
      if (!mesh.isClosed()) {
         return false;
      }
      Point3d pnt = new Point3d();
      Vector3d nrm = new Vector3d();
      face.computeWorldCentroid (pnt);
      face.getWorldNormal (nrm);
      pnt.scaledAdd (-myPositionTol, nrm);
      return BVFeatureQuery.isInsideOrientedMesh (mesh, pnt);
   }

   /**
    * Computes the boundary mesh of a CSG volume, using the meshes and
    * contours described in the supplied {@link ContactInfo} object, which
    * must correspond to those associated with the most recent intersection
    * contours computed by this intersector. The CSG volume type is
    * determined by the region types of {@code cinfo}, as described for
    * {@link #createCSGMesh(RegionType,RegionType)}. The penetration regions
    * themselves are not used.
    *
    * @param cinfo meshes, contours and region types from which the CSG
    * boundary is to be constructed
    * @return bounding mesh for resulting CSG volume
    * @throws IllegalStateException if the contours and meshes 
    * do not match the contours most recently produced by this intersector
    */
   public PolygonalMesh createCSGMesh (ContactInfo cinfo) {
      if (cinfo.myMesh0 != myMesh0 ||
          cinfo.myMesh1 != myMesh1 ||
          cinfo.myContours != myContours) {
         throw new IllegalStateException (
            "Meshes and/or contours contained in <code>cinfo</code> do not "+
            "match the contours most recently produced by this intersector");
      }
      return createCSGMesh (cinfo.getRegionsType(0), cinfo.getRegionsType(1));
   }

   /**
    * Computes the boundary mesh of a CSG volume, using the meshes of the
    * most recent intersection query of this intersector (and, if the old
    * CSG engine is selected, its contours; see {@link
    * #setUseNewCSGEngine}). Faces are subdivided using exact topology (see
    * the class documentation).
    *
    * <p>Whether or not the regions for each mesh are "inside" or
    * "outside" the opposite mesh determines the type
    * of CSG volume produced:
    * 
    * <table>
    * <caption>CSG volume types</caption>
    *   <tr>
    *     <th>mesh0 regions</th>
    *     <th>mesh1 regions</th>
    *     <th>CSG volume</th>
    *   </tr>
    *   <tr>
    *     <td>inside</td>
    *     <td>inside</td>
    *     <td>intersection</td>
    *   </tr>
    *   <tr>
    *     <td>outside</td>
    *     <td>outside</td>
    *     <td>union</td>
    *   </tr>
    *   <tr>
    *     <td>outside</td>
    *     <td>inside</td>
    *     <td>difference (mesh0-mesh1)</td>
    *   </tr>
    *   <tr>
    *     <td>inside</td>
    *     <td>outside</td>
    *     <td>difference (mesh1-mesh0)</td>
    *   </tr>
    *   <tr>
    *     <td>inside</td>
    *     <td>none</td>
    *     <td>portion of mesh0 inside intersection</td>
    *   </tr>
    *   <tr>
    *     <td>outside</td>
    *     <td>none</td>
    *     <td>portion of mesh0 outside intersection</td>
    *   </tr>
    *   <tr>
    *     <td>none</td>
    *     <td>inside</td>
    *     <td>portion of mesh1 inside intersection</td>
    *   </tr>
    *   <tr>
    *     <td>none</td>
    *     <td>outside</td>
    *     <td>portion of mesh1 outside intersection</td>
    *   </tr>
    * </table>
    *
    * <p>The meshes are normally closed. Open meshes are also handled: as
    * with the original CSG method, a contour is ignored for a given mesh
    * unless it divides it (i.e., is closed, or ends on open edges of the
    * mesh at both ends), and orientation then determines inside and
    * outside. Mesh components without dividing contours are inside if
    * they are inside the other mesh, which is never the case if the other
    * mesh is open.
    *
    * @param regions0 regions of mesh0 to be included
    * @param regions1 regions of mesh1 to be included
    * @return bounding mesh for resulting CSG volume
    * @throws IllegalStateException if no contours have been computed
    */
   public PolygonalMesh createCSGMesh (
      RegionType regions0, RegionType regions1) {
      if (csgUseNewEngine) {
         if (myMesh0 == null) {
            throw new IllegalStateException (
               "No previous call was made to generate intersection contours");
         }
         return createCSGMeshNew (regions0, regions1);
      }
      return createCSGMeshOld (regions0, regions1);
   }

   /**
    * Implements {@link #createCSGMesh(RegionType,RegionType)} using the
    * engine based on winding levels ({@link CSGBuilder}). Only the meshes of
    * the most recent intersection are used, not its contours.
    */
   private PolygonalMesh createCSGMeshNew (
      RegionType regions0, RegionType regions1) {
      clearCSGCounts();
      long tp = CsgProfiler.start();
      BVTree bvh0, bvh1;
      myTreeType = myCSGBVTreeType;
      try {
         bvh0 = getBVTree (myMesh0);
         bvh1 = (myMesh1 == myMesh0 ? bvh0 : getBVTree (myMesh1));
      }
      finally {
         myTreeType = BVTree.Type.DEFAULT;
      }
      CsgProfiler.mark (CsgProfiler.Phase.BVH_BUILD, tp);
      CSGBuilder csg = new CSGBuilder (
         myMesh0, myMesh1, bvh0, bvh1, myPositionTol, myMaxLength,
         myReconditionTol, reconditionTol());
      csg.setDebug (csgCheck);
      myLastCSG = csg;
      return csg.compute (regions0, regions1);
   }

   /**
    * Sets the meshes and tolerances for a CSG operation with the new
    * engine, which does not need contours.
    */
   private void setCSGMeshes (PolygonalMesh mesh0, PolygonalMesh mesh1) {
      if (!mesh0.isTriangular() | !mesh1.isTriangular()) {
         throw new RuntimeException ("collision with non-triangular mesh");
      }
      long tp = CsgProfiler.start();
      myMesh0 = mesh0;
      myMesh1 = mesh1;
      double maxRadius =
         Math.max(RenderableUtils.getRadius(mesh0),
                  RenderableUtils.getRadius(mesh1));
      myMaxLength = 2*maxRadius;
      myPositionTol = DOUBLE_PREC*maxRadius;
      myAreaTol = DOUBLE_PREC*maxRadius*maxRadius;
      myContours = null;
      CsgProfiler.mark (CsgProfiler.Phase.SETUP, tp);
   }

   private PolygonalMesh createCSGMeshOld (
      RegionType regions0, RegionType regions1) {
      if (myContours == null) {
         throw new IllegalStateException (
            "No previous call was made to generate intersection contours");
      }
      clearCSGCounts();
      long tp = CsgProfiler.start();
      CsgBuilder bld = new CsgBuilder (myContours);

      RegionType[] rtypes = new RegionType[] { regions0, regions1 };
      boolean clockwise0 = (regions0 == RegionType.OUTSIDE);
      boolean clockwise1 = (regions1 == RegionType.INSIDE);
      boolean[] flip = new boolean[] {
         regions1 != RegionType.NONE && !clockwise0 && !clockwise1,
         regions0 != RegionType.NONE && clockwise0 && clockwise1 };

      // subdivide the faces of each mesh
      for (int meshNum=0; meshNum<2; meshNum++) {
         if (rtypes[meshNum] == RegionType.NONE) {
            continue;
         }
         PolygonalMesh mesh = getMesh (meshNum);
         bld.findFaceCuts (myContours, mesh);
         if (myUncrossMips) {
            uncrossEdgeMips (mesh, bld);
         }
         tp = CsgProfiler.mark (CsgProfiler.Phase.FACE_CUTS, tp);
         LongHashMap<CsgRegion> pieceMap = new LongHashMap<>();
         boolean[] isCut = findCutFaces (mesh, bld);
         for (Face face : mesh.getFaces()) {
            if (isCut[face.getIndex()]) {
               subdivideFace (face, meshNum, bld, pieceMap);
            }
         }
         addUncutPatches (mesh, meshNum, isCut, bld, pieceMap);
         tp = CsgProfiler.mark (CsgProfiler.Phase.SUBDIVIDE, tp);
      }
      int[] flips = solveLabels (bld);
      ArrayList<ArrayList<CsgRegion>> keptRegions = new ArrayList<>();
      for (int meshNum=0; meshNum<2; meshNum++) {
         keptRegions.add (new ArrayList<>());
      }
      for (CsgRegion r : bld.myRegions) {
         int leftLabel = (r.meshNum == 0 ? 1 : 0);
         if (r.innerOf != null) {
            // set floating loop direction
            CsgLoop loop = r.innerOf;
            if (r.label == loop.parent.label) {
               csgLabelConflicts++;
            }
            if (r.label == (leftLabel ^ flips[loop.contourIdx])) {
               loop.innerCycle = loop.fwd;
               loop.holeCycle = reversed (loop.fwd);
            }
            else {
               loop.innerCycle = reversed (loop.fwd);
               loop.holeCycle = loop.fwd;
            }
            r.outer = loop.innerCycle;
         }
         int keep = (rtypes[r.meshNum] == RegionType.INSIDE ? 1 : 0);
         if (r.label == keep) {
            keptRegions.get(r.meshNum).add (r);
         }
      }
      tp = CsgProfiler.mark (CsgProfiler.Phase.LABELS, tp);
      // collect edges of kept regions, so that triangulation can avoid
      // creating duplicates
      int nkept = keptRegions.get(0).size() + keptRegions.get(1).size();
      bld.myEdgeSet = new LongHashSet (3*nkept); // edges incl. triangulation
      Polygon3dTriangulator triangulator = new Polygon3dTriangulator();
      triangulator.setEdgeSet (bld.myEdgeSet);
      triangulator.setTolerance (100*myPositionTol);
      triangulator.setPreferZeroBridges (false);
      triangulator.setImproveTriangles (CSGBuilder.csgFlip);
      for (ArrayList<CsgRegion> kept : keptRegions) {
         for (CsgRegion r : kept) {
            if (r.patchFaces != null) {
               // patch edges have no mips, and so cannot coincide with
               // diagonals created by triangulating other regions
               continue;
            }
            triangulator.addLoopEdges (r.outer);
            if (r.loopHoles != null) {
               for (CsgLoop loop : r.loopHoles) {
                  triangulator.addLoopEdges (loop.holeCycle);
               }
            }
            if (r.fixedHoles != null) {
               for (int[] hole : r.fixedHoles) {
                  triangulator.addLoopEdges (hole);
               }
            }
         }
      }
      tp = CsgProfiler.mark (CsgProfiler.Phase.EDGE_SET, tp);
      // triangulate
      ArrayList<int[]> tris = new ArrayList<>();
      for (int meshNum=0; meshNum<2; meshNum++) {
         int oldSize = tris.size();
         for (CsgRegion r : keptRegions.get(meshNum)) {
            if (r.patchFaces != null) {
               for (Face face : r.patchFaces) {
                  tris.add (faceVertexIds (face, meshNum, bld));
               }
            }
            else {
               triangulateRegion (tris, r, triangulator, bld.myPos);
            }
         }
         if (flip[meshNum]) {
            for (int k=oldSize; k<tris.size(); k++) {
               int[] tri = tris.get(k);
               int tmp = tri[1]; tri[1] = tri[2]; tri[2] = tmp;
            }
         }
      }
      csgEarFallbacks += triangulator.numFallbackEars();
      csgDuplicateEdges += triangulator.numDuplicateEdges();
      tp = CsgProfiler.mark (CsgProfiler.Phase.TRIANGULATE, tp);
      // vertices on the contours (mips), used to localize reconditioning
      int numMeshVtxs = bld.myNumVtxs0 + getMesh(1).numVertices();
      boolean[] isMip = new boolean[bld.myPos.length];
      for (int gid=numMeshVtxs; gid<isMip.length; gid++) {
         isMip[gid] = true;
      }
      ManifoldMeshBuilder builder = CSGBuilder.createMeshBuilder (
         myPositionTol, myReconditionTol, reconditionTol());
      builder.setRepairTopology (false);
      PolygonalMesh csgMesh = builder.build (bld.myPos, tris, isMip);
      csgWeldFallbacks += builder.numWeldFallbacks();
      csgReconRemainingBad = builder.numRemainingBad();
      csgSheetClusters = builder.numSheetClusters();
      return csgMesh;
   }


   /**
    * Triangulates a region, using a {@link Polygon3dTriangulator} whose
    * edge set and counters are those of the current CSG operation.
    */
   private void triangulateRegion (
      ArrayList<int[]> tris, CsgRegion r, Polygon3dTriangulator tri,
      Point3d[] pos) {

      ArrayList<int[]> holes = new ArrayList<>();
      if (r.loopHoles != null) {
         for (CsgLoop loop : r.loopHoles) {
            holes.add (loop.holeCycle);
         }
      }
      if (r.fixedHoles != null) {
         holes.addAll (r.fixedHoles);
      }
      tri.triangulate (
         tris, pos, r.outer, holes,
         new FaceFrame (r.face.getWorldNormal()).TPW);
   }

   /**
    * Returns the signed area of a cycle of vertices, projected into a face
    * frame.
    */
   private static double signedArea (
      int[] p, FaceFrame frame, Point3d[] pos) {
      double a = 0;
      for (int k=0; k<p.length; k++) {
         Point3d p0 = pos[p[k]], p1 = pos[p[(k+1)%p.length]];
         a += frame.x(p0)*frame.y(p1)-frame.x(p1)*frame.y(p0);
      }
      return a/2;
   }




   static int numCoincidentPnts = 0;
   //static int maxCoincidentMips = 0;
   //static int numCoincidentMips = 0;

   private void printFace (Face face) {
      HalfEdge he0 = face.firstHalfEdge();
      HalfEdge he = he0;
      do {
         System.out.println (
            he.getHead().getIndex()+" " +
            he.getHead().getWorldPoint().toString("%12.8f"));
         he = he.getNext();
      }
      while (he != he0);
   }


   private void printFaceMips (Face face) {
      HalfEdge he0 = face.firstHalfEdge();
      HalfEdge he = he0;
      do {
         EdgeInfo einfo = myEdgeInfos.get(he.getPrimary());
         System.out.println (
            "  " + he.vertexStr() +
            " " + (he == he.getPrimary() ?  ">" : "<"));
         NumberFormat fmt = new NumberFormat ("%3d");
         if (einfo != null) {
            int kstart = 0;
            int kinc = 1;
            int kend = einfo.numMips();
            if (he.getPrimary() != he) {
               kstart = einfo.numMips()-1;
               kinc = -1;
               kend = -1;
            }
            for (int k=kstart; k!=kend; k += kinc) {
               IntersectionPoint p = einfo.getMip(k);
               boolean entering = (p.findSegmentFace (face.getMesh()) == face);
               System.out.println (
                  "   " + fmt.format(p.contourIndex) + 
                  " " + p.toString("%12.8f") +
                  " " + getContourIndex(p.contour) + 
                  " " + (entering ? "E" : "X") + 
                  " " + (p.isCoincident() ? "C" : " "));
            }
         }
         he = he.getNext();
      }
      while (he != he0);
   }


   int[] findCoincidentBounds (
      IntersectionPoint p, EdgeInfo einfo) {
      
      int k = einfo.indexOfMip(p);
      int lo = k;
      while (lo > 0 &&
             einfo.getMip(lo-1).primaryCoincident == p.primaryCoincident) {
         lo--;
      }
      int hi = k;
      while (hi < einfo.numMips()-1 &&
             einfo.getMip(hi+1).primaryCoincident == p.primaryCoincident) {
         hi++;
      }
      return new int[] {lo, hi};
   }

   private int determineEdgeDirection (
      IntersectionPoint p0, IntersectionPoint p1, boolean convex, int idx) {

      if (idx%2 != 0) {
         convex = !convex;
      }
      if (convex) {
         return p0.headInsideFace() ? -1 : 1;
      }
      else {
         return p0.headInsideFace() ? 1 : -1;
      }
   }


    /**
    * Sorts the coincident points associated with p. All coincident points
    * associated with p are found by locating all coincident points along the
    * edge that have the same 'coincidentGroup'. These points are then examined
    * in contour order, and then convexity tests are applied to see if this
    * contour ordering corresponds to a positive or negative direction along
    * the edge.  The points are then repositioned along the edge accordingly.
    *
    * <p>The convexity tests are applied to adjacent points, with the most
    * robust tests (but possibly indeterminant) tests applied first, until a
    * definite result is found.
    *
    * <p>Note that if there are more than two coincident points, it is not
    * generally possible to do this ordering until the entire contour is
    * generated, because the convexity tests need to be applied between
    * adjacent pairs, and we don't know the correct adjacency relationships
    * until all points have been added.
    */
   void sortCoincidentPoints (IntersectionPoint p) {

      HalfEdge edge = p.edge;
      EdgeInfo einfo = myEdgeInfos.get(p.edge);
      // find the lohi indices of the coincident points
      int[] lohi = findCoincidentBounds (p, einfo);
      IntersectionPoint plo = p;

      boolean debug = false; // p.edge.faceStr().equals("34-37");
      
      if (debug) {
         System.out.println ("Sort coincident "+edge.faceStr());
         System.out.println ("lohi=" + lohi[0]+" " + lohi[1]);
      }

      
      int numc = lohi[1]-lohi[0]+1;
      int lo = lohi[0];
      IntersectionPoint[] points = new IntersectionPoint[numc];
      if (numc == 2) {
         points[0] = einfo.getMip(lo);
         points[1] = einfo.getMip(lo+1);
      }
      else {
         int cnt = 1;
         // stop at p, since a closed contour may lie entirely within
         // myPositionTol of it
         for (IntersectionPoint prev = p.prev(); prev!=null && prev!=p;
              prev = prev.prev()) {
            if (prev.primaryCoincident == p.primaryCoincident) {
               plo = prev;
               cnt++;
            }
            // equal wouldn't work here, as coincident points not always equal:
            if (prev.distance (p) > myPositionTol) {
               break;
            }
         }
         if (debug) {
            System.out.println ("plo=" + plo.contourIndex);
         }
         IntersectionPoint phi = p;
         // also stop at plo, so that points of a closed contour are not
         // counted twice
         for (IntersectionPoint next = p.next();
              next!=null && next!=p && next!=plo; next = next.next()) {
            if (next.primaryCoincident == p.primaryCoincident) {
               phi = next;
               cnt++;
            }
            // equal wouldn't work here, as coincident points not always equal:
            if (next.distance (p) > myPositionTol) {
               break;
            }
         }
         if (debug) {
            System.out.println ("phi=" + phi.contourIndex);
         }
         // cnt < numc is handled below by keeping the current edge order
         if (debug && cnt != numc) {
            System.out.println (
               "ERROR: cnt=" + cnt + " lohi=["+lohi[0]+","+lohi[1]+"]");
            if (false) {
               System.out.println ("problem written to contactTestFail.out");
               try {
                  SurfaceMeshIntersectorTest.writeProblem (
                     "contactTestFail.out", myMesh0, myMesh1, null);
               }
               catch (Exception e) {
                  e.printStackTrace();
               }
            }
         }
         if (!mySilentP && (debug || cnt > 2)) {
            System.out.println ("HIGH CNT=" + cnt);
         }
         
         int k = 0;
         IntersectionPoint primary = p.primaryCoincident;
         for (IntersectionPoint q=plo; k<cnt; q=q.next()) {
            if (q.primaryCoincident == primary) {
               //q.primaryCoincident = IntersectionPoint.COINCIDENT;
               points[k++] = q;
            }
         }
      }

      for (int k=0; k<numc; k++) {
         if (points[k] == null) {
            // Not all coincident points were found along the contour, so
            // the convexity tests cannot be applied. Keep the current edge
            // order; when building CSG meshes with createCSGMesh, the order
            // is subsequently corrected combinatorially by uncrossEdgeMips.
            for (int j=0; j<numc; j++) {
               einfo.getMip(lo+j).primaryCoincident =
                  IntersectionPoint.COINCIDENT;
            }
            return;
         }
      }
      int direction = 0;
      for (int i=0; i<numc-1; i++) {
         int res = commonEdgeConvexityTest (points[i], points[i+1], debug);
         if (res != -1) {
            direction = determineEdgeDirection (points[i], points[i+1], res==1, i);
            if (debug) System.out.println (
               "commonEdge res="+res+" mips "+points[i].contourIndex+" "+
               points[i+1].contourIndex);
            break;
         }
      }
      if (direction == 0) {
         for (int i=0; i<numc-1; i++) {
            int res = commonVertexConvexityTest (points[i], points[i+1], debug);
            if (res != -1) {
               direction = determineEdgeDirection (points[i], points[i+1], res==1, i);
            if (debug) System.out.println (
               "commonVertex res="+res+" mips "+points[i].contourIndex+" "+
               points[i+1].contourIndex);
               break;
            }
         }
      }
      if (direction == 0) {
         int res = distanceConvexityTest (points[0], points[1], debug);
         if (debug) System.out.println (
            "distanceConvexity res="+res+" mips "+points[0].contourIndex+" "+
            points[1].contourIndex);
         direction = determineEdgeDirection (points[0], points[1], res==1, 0);
      }

      for (int k=0; k<numc; k++) {
         IntersectionPoint q;
         if (direction==1) {
            q = points[numc-1-k];
         }
         else {
            q = points[k];
         }         
         einfo.setMip (lo+k, q);
         q.primaryCoincident = IntersectionPoint.COINCIDENT;
      }
   }

   void checkCoincidentPoints (IntersectionContour c) {
      for (IntersectionPoint p : c) {
         if (p.primaryCoincident != null &&
             p.primaryCoincident != IntersectionPoint.COINCIDENT) {
            sortCoincidentPoints (p);
         }
      }
   }


   void checkEdgeMipsParameterValue() {
      for (HalfEdge edge : myEdgeInfos.keySet()) {
         EdgeInfo einfo = myEdgeInfos.get(edge);
         Vector3d udir = new Vector3d();
         Point3d head = new Point3d();
         Point3d tail = new Point3d();
         edge.getHead().getWorldPoint (head);
         edge.getTail().getWorldPoint (tail);
         udir.sub (head, tail);
         double ulen = udir.norm();
         udir.scale (1/ulen);
         Vector3d r = new Vector3d();
         double[] svals = new double[einfo.numMips()];
         for (int i=0; i<einfo.numMips(); i++) {
            IntersectionPoint mip = einfo.getMip(i);
            r.sub (mip, tail);
            double s = r.dot(udir);
            if (s < 0) {
               s = 0;
            }
            else if (s > ulen) {
               s = ulen;
            }
            svals[i] = s;
         }
         for (int i=1; i<einfo.numMips(); i++) {
            IntersectionPoint mip = einfo.getMip(i);
            if (svals[i] < svals[i-1] &&
                (einfo.getMip(i).primaryCoincident != 
                 einfo.getMip(i-1).primaryCoincident)) {
               if (!mySilentP) {
                  System.out.println (
                     "MIP s decreasing: " + svals[i-1] + " vs " + svals[i]);
               }
            }
            else if (svals[i] == svals[i-1] && 
                     (einfo.getMip(i).primaryCoincident != 
                      einfo.getMip(i-1).primaryCoincident)) {
               if (!mySilentP) {
                  System.out.println (
                     "MIP s equal: " + svals[i-1] + " vs " + svals[i]);
               }
            }
         }
      }
   }

   /**
    * Examine corresponding nodes pairs in the lists nodes0 and nodes1
    * for intersecting triangles. When a new intersecting triangle
    * is found, use this as the starting point for tracing a new
    * intersection contour.
    */
   ArrayList<IntersectionContour> findIntersectionContours (
      ArrayList<BVNode> nodes0, ArrayList<BVNode> nodes1) {
      ArrayList<IntersectionContour> contours =
         new ArrayList<IntersectionContour>();
      myEdgeFaceIntersections.clear();
      myEdgeInfos.clear();
      myFaceCalcs0 = new FaceCalculator[myMesh0.numFaces()];
      myFaceCalcs1 = new FaceCalculator[myMesh1.numFaces()];

      myWorldCoords0 = worldCoords (myMesh0);
      myFaceVtxs0 = faceVertexOffsets (myMesh0);
      if (myMesh1 == myMesh0) {
         myWorldCoords1 = myWorldCoords0;
         myFaceVtxs1 = myFaceVtxs0;
      }
      else {
         myWorldCoords1 = worldCoords (myMesh1);
         myFaceVtxs1 = faceVertexOffsets (myMesh1);
      }
      for (int i = 0; i < nodes0.size(); i++) {
         BVNode node0 = nodes0.get (i);
         BVNode node1 = nodes1.get (i);
         Boundable[] elems0 = node0.getElements();
         Boundable[] elems1 = node1.getElements();
         // mark face pairs that may intersect; most leaf pairs have none
         if (!markCandidateFacePairs (elems0, elems1)) {
            continue;
         }
         int nc = findIntersectionContours (
            contours, elems1, elems0, /*edgeOnMesh0=*/true, myPairMask, true);
         // Find and add new contours.  next line is probably unnecessary if
         // mesh0 == mesh1.
         if (nc == 0) {
            findIntersectionContours (
               contours, elems0, elems1, /*edgeOnMesh0=*/false,
               myPairMask, false);
         }
      }
      myWorldCoords0 = myWorldCoords1 = null;
      myFaceVtxs0 = myFaceVtxs1 = null;
      if (myRemoveDegenerateContours) {
         removeDegenerateContours (contours);
      }
      myContours = contours; // myContours is used for debugging
      // make each contour counterClockwise with respect to mesh0
      for (IntersectionContour c : contours) {
         if (c.isClockwise (myMesh0, myMesh1)) {
            c.reverse();
         }
         checkCoincidentPoints (c);
      }
      if (true) {
         checkEdgeMipsParameterValue();
      }
      if (false) {
         for (IntersectionContour c : myContours) {
            System.out.println ("contour " + getContourIndex(c));
            c.printCornerPoints ("", "%18.14f,", null);
            for (IntersectionPoint p : c) {
               //System.out.println (toString (p));
            }
         }
      }
      
      return contours;
   }

   /**
    * Returns {@code true} if a contour is degenerate, meaning that it is
    * closed and all its points lie within the position tolerance of a single
    * line (which includes the case where all points are coincident). Such
    * contours arise when the meshes merely touch, such as when a vertex of
    * one mesh coincides with a vertex of the other, or when edges of the two
    * meshes are collinear and overlap. A degenerate contour encloses no area
    * on either mesh.
    */
   boolean isDegenerateContour (IntersectionContour c) {
      if (!c.isClosed() || c.size() == 0) {
         return false;
      }
      // find the point farthest from the first point
      Point3d p0 = c.get(0);
      Point3d pfar = p0;
      double dmax = 0;
      for (IntersectionPoint p : c) {
         double d = p.distance (p0);
         if (d > dmax) {
            dmax = d;
            pfar = p;
         }
      }
      if (dmax <= myPositionTol) {
         return true;
      }
      // check that all points lie within tolerance of the line through
      // p0 and pfar
      Vector3d u = new Vector3d();
      Vector3d r = new Vector3d();
      Vector3d x = new Vector3d();
      u.sub (pfar, p0);
      u.scale (1/dmax);
      for (IntersectionPoint p : c) {
         r.sub (p, p0);
         x.cross (u, r);
         if (x.norm() > myPositionTol) {
            return false;
         }
      }
      return true;
   }

   /**
    * Removes degenerate contours (as determined by {@link
    * #isDegenerateContour}) from a list of contours, along with the internal
    * edge data for their intersection points. Such contours enclose no area,
    * but their presence can otherwise result in inconsistent penetration
    * regions or CSG meshes, since the tolerance-based geometric tests used
    * for these can disagree with the topology implied by the contours. A
    * contour is not removed if any of its points is coincident with a point
    * of another contour.
    */
   void removeDegenerateContours (ArrayList<IntersectionContour> contours) {
      Iterator<IntersectionContour> it = contours.iterator();
      while (it.hasNext()) {
         IntersectionContour c = it.next();
         if (isDegenerateContour (c) && !hasCoincidentWithOtherContour (c)) {
            for (IntersectionPoint mip : c) {
               removeContourPoint (mip);
            }
            it.remove();
         }
      }
   }

   /**
    * Returns {@code true} if any point of {@code c} is coincident with a
    * point belonging to a different contour.
    */
   private boolean hasCoincidentWithOtherContour (IntersectionContour c) {
      for (IntersectionPoint mip : c) {
         if (mip.isCoincident()) {
            EdgeInfo einfo = myEdgeInfos.get (mip.edge);
            for (int i=0; i<einfo.numMips(); i++) {
               IntersectionPoint p = einfo.getMip(i);
               if (p.contour != c &&
                   p.primaryCoincident == mip.primaryCoincident) {
                  return true;
               }
            }
         }
      }
      return false;
   }

   /**
    * Look for intersecting triangles in elems0 and elems1. If a new
    * intersection is found, use this as the starting point for tracing a new
    * intersection contour.
    */
   public int findIntersectionContours (
      ArrayList<IntersectionContour> contours, 
      Boundable[] elems0, Boundable[] elems1, boolean edgeOnMesh0) {
      return findIntersectionContours (
         contours, elems0, elems1, edgeOnMesh0, null, false);
   }

   // mask of face pairs that may intersect, indexed by i0*elems1.length+i1
   // for leaf elements elems0 and elems1 (from mesh0 and mesh1)
   private boolean[] myPairMask = new boolean[16];

   /**
    * Sets myPairMask to indicate which face pairs in the leaf element arrays
    * elems0 and elems1 may intersect, by excluding pairs whose bounding boxes
    * are strictly disjoint, or where either face lies definitely on one side
    * of the other's plane. Returns false if no pair may intersect. The plane
    * test uses the same arithmetic as intersectEdgeFace(), and the box test
    * is exact, so exclusion does not change the results.
    */
   private boolean markCandidateFacePairs (
      Boundable[] elems0, Boundable[] elems1) {
      int n0 = elems0.length;
      int n1 = elems1.length;
      if (myPairMask.length < n0*n1) {
         myPairMask = new boolean[n0*n1];
      }
      boolean any = false;
      for (int i0=0; i0<n0; i0++) {
         int k0 = -1;
         if (elems0[i0] instanceof Face) {
            k0 = 3*((Face)elems0[i0]).getIndex();
         }
         for (int i1=0; i1<n1; i1++) {
            boolean may = true;
            if (k0 != -1 && elems1[i1] instanceof Face) {
               int k1 = 3*((Face)elems1[i1]).getIndex();
               int[] fv0 = myFaceVtxs0;
               int[] fv1 = myFaceVtxs1;
               double[] c0 = myWorldCoords0;
               double[] c1 = myWorldCoords1;
               may = (!RobustPreds.triangleBoxesDisjoint (
                         c0, fv0[k0], fv0[k0+1], fv0[k0+2],
                         c1, fv1[k1], fv1[k1+1], fv1[k1+2]) &&
                      !RobustPreds.triangleOnOneSideFast (
                         c0, fv0[k0], fv0[k0+1], fv0[k0+2],
                         c1, fv1[k1], fv1[k1+1], fv1[k1+2], myMaxLength) &&
                      !RobustPreds.triangleOnOneSideFast (
                         c1, fv1[k1], fv1[k1+1], fv1[k1+2],
                         c0, fv0[k0], fv0[k0+1], fv0[k0+2], myMaxLength));
            }
            myPairMask[i0*n1+i1] = may;
            any |= may;
         }
      }
      return any;
   }

   // world coordinates of mesh vertices, and coordinate offsets of face
   // vertices, used for the face pair tests in markCandidateFacePairs
   private double[] myWorldCoords0;
   private double[] myWorldCoords1;
   private int[] myFaceVtxs0;
   private int[] myFaceVtxs1;

   /**
    * Returns the world coordinates of the vertices of a mesh, computed as by
    * Vertex3d.getWorldPoint().
    */
   private static double[] worldCoords (PolygonalMesh mesh) {
      double[] coords = new double[3*mesh.numVertices()];
      int k = 0;
      for (Vertex3d v : mesh.getVertices()) {
         Point3d p = v.getWorldPoint();
         coords[k++] = p.x;
         coords[k++] = p.y;
         coords[k++] = p.z;
      }
      return coords;
   }

   /**
    * Returns the coordinate offsets of the vertices of each face of a
    * triangular mesh, in the order of its half-edges starting at the tail of
    * he0.
    */
   private static int[] faceVertexOffsets (PolygonalMesh mesh) {
      int[] offs = new int[3*mesh.numFaces()];
      int k = 0;
      for (Face f : mesh.getFaces()) {
         HalfEdge he = f.firstHalfEdge();
         offs[k++] = 3*he.getTail().getIndex();
         offs[k++] = 3*he.getHead().getIndex();
         offs[k++] = 3*he.getNext().getHead().getIndex();
      }
      return offs;
   }

   /**
    * Implements findIntersectionContours. If mask is non-null, an edge of
    * elems1[i1] is tested against elems0[i0] only if the mask entry for the
    * pair is set, where the entry index is i0*elems1.length+i1, or
    * i1*elems0.length+i0 if transposed is true.
    */
   private int findIntersectionContours (
      ArrayList<IntersectionContour> contours, 
      Boundable[] elems0, Boundable[] elems1, boolean edgeOnMesh0,
      boolean[] mask, boolean transposed) {

      int nfound = 0;
      int n0 = elems0.length;
      int n1 = elems1.length;
      EdgeFacePair edgeFacePair = new EdgeFacePair();
      for (int i1=0; i1<n1; i1++) {
         Boundable elem1 = elems1[i1];
         if (elem1 instanceof Face) {
            Face f1 = (Face)elem1;
            HalfEdge he0 = f1.firstHalfEdge();
            HalfEdge he = he0;
            do {
               if (he.isPrimary()) {
                  for (int i0=0; i0<n0; i0++) {
                     Boundable elem0 = elems0[i0];
                     if (mask != null &&
                         !mask[transposed ? i1*n0+i0 : i0*n1+i1]) {
                        continue;
                     }
                     if (elem0 instanceof Face) {
                        Face f0 = (Face)elem0;
                        // test first, since nearly all pairs miss; then
                        // check edgeFaceIntersections to see if this
                        // edge/face pair is already accounted for
                        if (intersectEdgeFace (
                               he, f0, myWorkPoint, edgeOnMesh0)) {
                           edgeFacePair.set (he, f0);
                           if (myEdgeFaceIntersections.get (edgeFacePair) == null) {
                              IntersectionContour c =
                                 findIntersectionContour (he, f0, edgeOnMesh0);
                              if (c != null) {
                                 contours.add (c);
                                 nfound++;
                              }
                           }
                        }
                     }
                  }
               }
               he = he.getNext();
            }
            while (he != he0);
         }
      }
      return nfound;
   }

   /*
    * Given a Face and a HalfEdge from two PolygonalMeshes that intersect at an
    * initial MeshIntersectionPoint, trace their intersection contour. Return a
    * MeshIntersectionContour of MeshIntersectionPoints. Stop tracing when: -
    * the contour is closed, - a duplicate intersection point is encountered -
    * the maximum number of points (maxContourPoints) is exceeded, or - the edge
    * of the mesh surface is encountered.
    */
   private IntersectionContour findIntersectionContour (
      HalfEdge edge, Face f, boolean edgeOnMesh0) {

      IntersectionContour contour = new IntersectionContour();
      IntersectionPoint mip = myWorkPoint;
      if (!addContourPoint (myWorkPoint, contour)) {
         return null; // May be rejected if it's a duplicate intersection.
      }
      myWorkPoint = new IntersectionPoint();

      // There are two possible directions to trace. First choose the one
      // associated with this half edge.
      Face edgeFace = mip.edge.getFace();
      if (edgeFace != null) {
         traceIntersectionContour (contour, edgeFace, edgeOnMesh0);
      }
      if (traceContourDebug) {
         System.out.println ("isContinuable=" + contour.isContinuable);
         System.out.println ("isClosed=" + contour.isClosed());
      }
      
      if (contour.isContinuable) {
         // The contour encountered a mesh edge and is open. Continue the trace
         // in the opposite direction.
         HalfEdge opposite = mip.edge.opposite;
         if (opposite != null) {
            edgeFace = opposite.getFace();
            if (edgeFace != null) {
               contour.reverse();
               traceIntersectionContour (contour, edgeFace, edgeOnMesh0);
            }
         }
      }
      if (contour.size() == 1) {
         if (traceContourDebug) {
            System.out.println ("single point or coincident contour");
         }         
         removeContourPoint (contour.get(0));
         return null;
      }
      return contour;
   }

   /*
    * contour is an ArrayList of MeshIntersectionPoints with one element. The
    * first element is the intersection of edge and otherFace. edgeFace is an
    * adjacent edge to otherFace. It provides the initial search direction. Find
    * successive points in the intersection to continue the contour until it is
    * closed or an edge is encountered or it becomes too large.
    *
    * <p>
    * The contour has flags isClosed and isContinuable which are set
    * when points are added to it.
    *
    * The basic idea is this: given an intersection edge0/Face1 between Face0
    * and Face1, find the next intersection by intersecting edge0.opposite with
    * Face1 and discarding the intersection involving edge0. That will yield
    * either an intersection edgex/Face1 or edgey/edge.opposite, where edgex !=
    * edge0 is an edge of edge.opposite, or edgey is an edge of Face1.
    */
   private void traceIntersectionContour (
      IntersectionContour contour, 
      Face anEdgeFace, boolean edgeOnMesh0) {
      //SurfaceMeshCollider.collisionMetrics.walkTime -= System.nanoTime();
      IntersectionPoint mip = contour.get (contour.size()-1);
      Face edgeFace = anEdgeFace;
      Face otherFace = mip.face;
      Face tmpFace;
      HalfEdge edge = mip.edge;
      HalfEdge nextEdge = null;
      do {
         nextEdge =
            differentEdgeIntersectingFace (edgeFace, otherFace, edge, contour);
         if (nextEdge != null) {
            edge = nextEdge.opposite; // Move to next edge and face in the same
                                      // mesh radiating from the same vertex.
            if (edge == null) {
               // contour.openMesh = true;
               edgeFace = null;
            }
            else {
               edgeFace = edge.getFace();
            }
         }
         else {
            edge = edgeIntersectingFace (otherFace, edgeFace, contour);
            if (edge == null) {
               if (traceContourDebug) {
                  System.out.println ("edgeFace set to null");
               }
               edgeFace = null;
            }
            else {
               edge = edge.opposite;
               if (edge == null) {
                  // contour.openMesh = true;
                  edgeFace = null;
               }
               else {
                  tmpFace = edge.getFace(); // Chain-linked triangles - swap
                                            // meshes and continue.
                  otherFace = edgeFace;
                  edgeFace = tmpFace;
               }
            }
         }
      }
      while (edgeFace != null && contour.isContinuable);
   }


//   private boolean circledAround (
//      IntersectionPoint mip, IntersectionPoint lastAdded) {
//
//      for (IntersectionPoint p=mip.prev(); p!=lastAdded; p=p.prev()) {
//         if (p.distance(lastAdded) > myPositionTol) {
//            return true;
//         }
//      }
//      return false;
//   }
//
   
   EdgeInfo getEdgeInfo (HalfEdge edge) {
      EdgeInfo einfo = myEdgeInfos.get (edge);
      if (einfo == null) {
         einfo = new EdgeInfo(edge);
         myEdgeInfos.put (edge, einfo);
      }
      return einfo;
   }
   /*
    * Remember all the intersection points for the edge, in sorted order of
    * increasing distance from edge.tail. Mark coincident einfo.
    */
   void addIntersectionToEdge (IntersectionPoint mip) {
      EdgeInfo einfo = getEdgeInfo (mip.edge);
      numEdgeAdds++;
      if (einfo.numMips() == 0) {
         einfo.addMip (mip);
         return;
      }
      int idx;   // insertion index within mips list
      int q = 0; // comparision variable between mips
      int firstCoincidentIdx = -1;
      EdgeInfo.PointData mdata = null;
      double s = einfo.project(mip);
      for (idx=0; idx<einfo.numMips(); idx++) {
         mdata = einfo.getMipData (idx);
         if (mdata.s < s-myPositionTol) {
            q = 1;
         }
         else if (mdata.s > s+myPositionTol) {
            q = -1;
         }
         else {
            q = RobustPreds.closestIntersection (
               mip.face, mip.edge, mdata.pnt.face);
            numClosestIntersectionCalls++;
         }
         if (q == 0) {
            if (firstCoincidentIdx == -1) {
               firstCoincidentIdx = idx;
            }
         }
         if (q < 0) {
            break;
         }
      }
      if (firstCoincidentIdx != -1) {
         IntersectionPoint m = einfo.getMip(firstCoincidentIdx);
         if (!m.isCoincident()) {
            // first conincident pair
            m.primaryCoincident = m;
         }
         mip.primaryCoincident = m.primaryCoincident;
      }

         
      einfo.addMip (idx, mip, s);
      if (debug) {
         //System.out.println ("Face mips");
         //printFaceMips (mip.edge.getFace());
      }
   }


   private HalfEdge findEdgeForVertex (Face face, Vertex3d vtx) {
      HalfEdge he0 = face.firstHalfEdge();
      HalfEdge he = he0;
      do {
         if (he.getHead() == vtx) {
            return he;
         }
         he = he.getNext();
      }
      while (he != he0);
      return null;
   }

//   private double distanceToEdge (HalfEdge he, Vertex3d vtx) {
//      return LineSegment.distance (
//         he.getTail().pnt, he.getHead().pnt, vtx.pnt);
//   }
//
   private double distanceToFace (Point3d pnt, Face face, boolean debug) {
      Point3d near = new Point3d();
      face.nearestWorldPointTriangle (near, pnt);
      return near.distance (pnt);
   }

   private int distanceConvexityTest (
      IntersectionPoint p0, IntersectionPoint p1, boolean debug) {

      Point3d head = new Point3d();
      Point3d tail = new Point3d();
      p0.edge.getHead().getWorldPoint (head);
      p0.edge.getTail().getWorldPoint (tail);

      double distHeadFace0 = distanceToFace (head, p0.face, debug);
      double distTailFace0 = distanceToFace (tail, p0.face, debug);
      double distHeadFace1 = distanceToFace (head, p1.face, debug);
      double distTailFace1 = distanceToFace (tail, p1.face, debug);

      if (debug) {
         System.out.println (
            " faces: " + p0.face.getIndex() + " " + p1.face.getIndex());
         System.out.println (
            " distances: head0=" + distHeadFace0 + " head1=" + distHeadFace1 +
            " tail0=" + distTailFace0 + " tail1=" + distTailFace1);
      }
      

      if (Math.abs(distHeadFace0-distHeadFace1) >
          Math.abs(distTailFace0-distTailFace1)) {
         // head has largest distance differential, so base decision on it
         if (distHeadFace0 < distHeadFace1) {
            // head is closer to face0
            if (debug) {
               System.out.println (
                  "CONVEX "+p0.edge.faceStr()+
                  ": face distance head closer to face0 "+p0.face.getIndex());
            }
            return p0.headInsideFace() ? 0 : 1;        
         }
         else {
            // head is closer to face1
            if (debug) {
               System.out.println (
                  "CONVEX "+p0.edge.faceStr()+
                  ": face distance head closer to face1 "+p1.face.getIndex());
            }
            return p1.headInsideFace() ? 0 : 1;        
         }
      }
      else {
         // tail has largest distance differential, so base decision on it
         if (distTailFace0 < distTailFace1) {
            // tail is closer to face0
            if (debug) {
               System.out.println (
                  "CONVEX "+p0.edge.faceStr()+
                  ": face distance tail closer to face0 "+p0.face.getIndex());
            }
            return p0.headInsideFace() ? 1 : 0;            
         }
         else {
            // tail is closer to face1
            if (debug) {
               System.out.println (
                  "CONVEX "+p0.edge.faceStr()+
                  ": face distance tail closer to face1 "+p1.face.getIndex());
            }
            return p1.headInsideFace() ? 1 : 0;       
         }
      }
   }


   /**
    * See if the faces associated with p0 and p1 have a common edge, and if
    * they do, determine convexity by using an orientation test between p0.face
    * and a non-adjacent vertex on p1.face. Return 1 if the faces are convex
    * and 0 if they are not, or -1 if convexity cannot be determined (i.e., the
    * faces do not have a common edge).
    */
   private int commonEdgeConvexityTest (
      IntersectionPoint p0, IntersectionPoint p1, boolean debug) {

      // start by seeing if faces should have a common edge
      HalfEdge he0 = p0.face.firstHalfEdge();
      HalfEdge he = he0;
      do {
         if (he.opposite != null && he.opposite.getFace() == p1.face) {
            // common edge found - find non-adjacent vertex on opposite face
            // and check convexity using that
            Vertex3d nonAdjacentVtx = he.opposite.getNext().getHead();
            boolean inside = vertexInsideFace (nonAdjacentVtx, p0.face, myMesh0);
            if (debug) {
               System.out.println (
                  "CONVEX "+p0.edge.faceStr()+
                  ": common edge " + inside);
            }
            return inside ? 1 : 0;
         }
         he = he.getNext();
      }
      while (he != he0);
      return -1;
   }

   /**
    * See if the faces associated with p0 and p1 have a common vertex, and then
    * if one face is completely the plane of the other, use that to establish
    * convexity. Return 1 if the faces are convex and 0 if they are not, or -1
    * if convexity cannot be determined (i.e., the faces do not have a common
    * vertex or one is not completely inside the plane of the other.
    */
   private int commonVertexConvexityTest (
      IntersectionPoint p0, IntersectionPoint p1, boolean debug) {

      HalfEdge he0 = p0.face.firstHalfEdge();
      HalfEdge he = he0;
      if (debug) {
         System.out.println ("Looking for common vertex");
      }
      HalfEdge commonVtxEdge1 = null;
      HalfEdge commonVtxEdge0 = null;
      do {
         commonVtxEdge1 = findEdgeForVertex (p1.face, he.getHead());
         if (commonVtxEdge1 != null) {
            commonVtxEdge0 = he;
            break;
         }
         he = he.getNext();
      }
      while (he != he0);      

      if (commonVtxEdge1 == null) {
         return -1;
      }
         
      Vertex3d vtx1 = commonVtxEdge1.getNext().getHead();
      Vertex3d vtx2 = commonVtxEdge1.getNext().getNext().getHead();

      boolean inside1 = vertexInsideFace (vtx1, p0.face, myMesh0);
      boolean inside2 = vertexInsideFace (vtx2, p0.face, myMesh0);

      if (inside1 == inside2) {
         if (debug) {
            System.out.println (
               "CONVEX "+p0.edge.faceStr()+
               ": used vertex inside face " + inside1);
         }
         return inside1 ? 1 : 0;
      }

      // try with respect to p1.face

      Vertex3d vtx1_0 = commonVtxEdge0.getNext().getHead();
      Vertex3d vtx2_0 = commonVtxEdge0.getNext().getNext().getHead();

      boolean inside1_0 = vertexInsideFace (vtx1_0, p1.face, myMesh0);
      boolean inside2_0 = vertexInsideFace (vtx2_0, p1.face, myMesh0);

      if (inside1_0 == inside2_0) {
         if (debug) {System.out.println (
               "CONVEX "+p0.edge.faceStr()+
               ": resolved with other face " + inside1_0);
         }
         return inside1_0 ? 1 : 0;
      }
      return -1;
   }

   private boolean vertexInsideFace (Vertex3d vtx, Face face, MeshBase mesh) {

      HalfEdge he0 = face.firstHalfEdge();
      HalfEdge he = he0;
      Vertex3d v0 = he.getHead();
      he = he.getNext();
      Vertex3d v1 = he.getHead();
      he = he.getNext();
      Vertex3d v2 = he.getHead();

      return RobustPreds.orient3d (
         v0, v1, v2, vtx, vtx.getMesh()==mesh, /*worldCoords=*/true);
   }

   /**
    * Remove an intersection point <code>mip</code> from the set of
    * intersections associated with its edge.
    */
   void removeIntersectionFromEdge (IntersectionPoint mip) {
      EdgeInfo einfo = myEdgeInfos.get (mip.edge);
      if (einfo == null) {
         writeErrorFile (/*csg=*/null);
         throw new InternalErrorException (
            "No edge intersections found for edge + " + mip.edge.vertexStr());
      }
      int i = einfo.indexOfMip (mip);
      if (i == -1) {
         writeErrorFile (/*csg=*/null);
         throw new InternalErrorException (
            "Intersection point not found on edge + " + mip.edge.vertexStr());
      }         
//      if (mip.isCoincident) {
//         // XXX need to fix this
//      }
      einfo.removeMip (i);
//      if (einfo.isEmpty()) {
//         myEdgeInfos.remove (mip.edge);
//      }
   }
   
   /**
    * Check if an edge belongs to a specified mesh.
    */
   static boolean edgeOnMesh (HalfEdge edge, PolygonalMesh mesh) {
      return edge.getHead().getMesh() == mesh;
   }

   /**
    * Return the edge of a face that contains an intersection point.
    */
   HalfEdge getPointEdge (IntersectionPoint pa, Face face) {
      PolygonalMesh mesh = (PolygonalMesh)face.getMesh();
      if (edgeOnMesh (pa.edge, mesh)) {
         if (pa.edge.getFace() == face) {
            return pa.edge;
         }
         else if (pa.edge.getOppositeFace() == face) {
            return pa.edge.opposite;
         }
         else {
            writeErrorFile (/*csg=*/null);
            throw new InternalErrorException (
               "Face edge not found for point " + pa);
         }
      }
      else {
         (new Throwable()).printStackTrace(); 
         System.out.println ("GETTING POINT EDGE FROM FACE");
         System.out.println ("face=" + face.getIndex());
         System.out.println ("mesh0=" + (face.getMesh() == myMesh0));
         System.out.println ("pa=" + pa.contourIndex);
         System.out.println (
            "pa.edge=" + pa.edge.faceStr());
         // convert pa to mesh local coordinates
         Point3d paLoc = new Point3d(pa);
         paLoc.inverseTransform (mesh.getMeshToWorld());
         HalfEdge he0 = face.firstHalfEdge();
         HalfEdge he = he0;
         HalfEdge heMin = null;
         double dmin = Double.POSITIVE_INFINITY;
         do {
            double d = LineSegment.distance (
               he.getHead().getWorldPoint(),
               he.getTail().getWorldPoint(), paLoc);
            if (d < dmin) {
               heMin = he;
               dmin = d;
            }
            he = he.getNext();
         }
         while (he != he0);
         return heMin;         
      }
   }

   String debugMipEdge = "";

   /**
    * Given a mesh intersection point associated with an edge, find the
    * nearest intersection point along the "inside" direction of the
    * associated edge. If no such point is found, return <code>null</code>.
    * "Inside" direction means the direction facing into the penetration
    * volume between the two meshes.
    * 
    * @param p intersection point being queried
    * @param edge edge on which the intersection point lies
    * @param mesh mesh to which the intersection point belongs
    * is directed from the tail to the head.
    * @return nearest intersection point along the "inside" direction of the edge
    */
   IntersectionPoint nearestInsideMip (
      IntersectionPoint p, HalfEdge edge, 
      Vertex3d insideVtx, PolygonalMesh mesh) {

      EdgeInfo einfo = myEdgeInfos.get (edge.getPrimary());

      boolean debug = debugMipEdge.equals (edge.vertexStr());

      if (einfo != null && einfo.numMips() > 0) {
         int k = einfo.indexOfMip (p);
         if (debug) {
            NumberFormat fmt = new NumberFormat ("%2d ");
            for (int j=0; j<einfo.numMips(); j++) {
               IntersectionPoint mp = einfo.getMip(j);
               String prefix = (j == k ? "* " : "  ");
               prefix += fmt.format (getContourIndex(mp.contour));
               prefix += (mp.isCoincident() ? "C " : "  ");
               System.out.println (prefix + mp.toString("%g"));
            }
            System.out.println ("k=" + k);
         }

         if (debug) {
            for (int ii=p.contourIndex-3; ii<p.contourIndex+4; ii++) {
               System.out.println (
                  toString (p.contour.getWrapped(ii)));
            }
         }

         if (k != -1) {
            if (edge.getPrimary().getHead() == insideVtx) { //p.headInsideFace() ^ !inside) {
               // search towards the head
               while (k < einfo.numMips()-1) {
                  IntersectionPoint mip = einfo.getMip(++k);
                  if (mip.contour.dividesMesh (mesh)) {
                     return mip;
                  }
               }
            }
            else {
               // search towards the tail
               while (k > 0) {
                  IntersectionPoint mip = einfo.getMip(--k);
                  if (mip.contour.dividesMesh (mesh)) {
                     return mip;
                  }                 
               }
            }
         }
         else {
            writeErrorFile (/*csg=*/null);
            throw new InternalErrorException (
               "intersection point not recorded by its edge");
         }
      }
      if (debug) {
         System.out.println ("No nearest inside mip");
      }
      return null;
   }

//   String insideVertexDebug = "";
   
//   static int inside = 0;
//   static int outside = 0;

//   /**
//    * Returns the vertex that is on the inside of an edge associated
//    * with an intersection point.
//    */
//   Vertex3d getInsideVertex (IntersectionPoint p, boolean inside) {
//      if (p.headInsideFace() ^ !inside) {
//         return p.edge.getHead();
//      }
//      else {
//         return p.edge.getTail();
//      }
//   }
   
   /**
    * For a given edge, return the nearest intersection point to a specified
    * vertex on that edge, or <code>null</code> if the edge contains no
    * intersection points.
    */
   IntersectionPoint nearestMipToVertex (
      HalfEdge edge, Vertex3d v, PolygonalMesh mesh) {
      EdgeInfo einfo = myEdgeInfos.get (edge);
      if (einfo != null && einfo.numMips() > 0) {
         if (v == edge.getTail()) {
            for (int k=0; k<einfo.numMips(); k++) {
               IntersectionPoint mip = einfo.getMip(k);
               if (mip.contour.dividesMesh (mesh)) {
                  return mip;
               }
            }
         }
         else {
            for (int k=einfo.numMips()-1; k>=0; k--) {
               IntersectionPoint mip = einfo.getMip(k);
               if (mip.contour.dividesMesh (mesh)) {
                  return mip;
               }
            }            
         }
      }
      return null;
   }

   static int maxCoincident = 0;
   static int numCoincident = 0;
   static int numMarkedCoincident = 0;
   //static int numFaceOutsideTests = 0;

   static int fcalcDebugIdx = -1; //3; // 10; //69;
   static boolean fcalcDebugMesh0 = true;

   private void writeErrorFile (CSG csg) {
      if (writeErrorFiles) {                    
         File tempFile;
         try {
            tempFile = File.createTempFile ("smi_error_", ".txt");
            PrintWriter pw = new IndentingPrintWriter (
               new PrintWriter (new BufferedWriter (new FileWriter (tempFile))));
            SurfaceMeshIntersectorTest.writeProblem (
               pw, myMesh0, myMesh1, null, csg);
            pw.close();
         }
         catch (IOException e) {
            System.out.println ("Error trying to write error file");
            e.printStackTrace();
            return;
         }
         System.err.println ("Error file written to "+tempFile);
      }
   }

   /**
    * Computes intersecting area information for a particular face. For
    * efficiency, this calculation is done with respect to the dominant plane
    * (in world coordinates) associated with the face - i.e., the plane that is
    * perpendicular to the largest component of the face normal.
    */
   class FaceCalculator extends Polygon3dCalc {

      Face myFace;
      IntersectionContour contour; // current contour
      double outsideArea; // computed outside area for this face
      
      HalfEdge myHe0;
      EdgeInfo myEdgeInfo0;
      HalfEdge myHe1;
      EdgeInfo myEdgeInfo1;
      HalfEdge myHe2;
      EdgeInfo myEdgeInfo2;

      boolean debug = false;


      boolean myClockwise;

      public void initializeForEdgeCalcs (boolean clockwise, boolean debug) {
         myClockwise = clockwise;
         this.debug = debug;
         if (myEdgeInfo1 == null) {
            myHe1 = myHe0.getNext();
            myEdgeInfo1 = getEdgeInfo (myHe1.getPrimary());
            myHe2 = myHe1.getNext();
            myEdgeInfo2 = getEdgeInfo (myHe2.getPrimary());           
         }
      }
      
      public FaceCalculator (Face face) {
         this.myFace = face;
         debug =
            (face.getIndex() == fcalcDebugIdx &&
             fcalcDebugMesh0 == (face.getMesh() == myMesh0));
         setDominantPlane (face);

         myHe0 = face.firstHalfEdge();
         myEdgeInfo0 = getEdgeInfo (myHe0.getPrimary());
      }
      
      void setDominantPlane (Face face) {
         Vector3d nrm = new Vector3d();
         face.getWorldNormal (nrm);
         setPlane (nrm);
      }

      void clearOutsideArea() {
         outsideArea = 0;
      }
      
      double addOutsideArea (Point3d p1, Point3d p2, boolean clockwise) {
         double a = computeArea (myEdgeInfo0.myTail, p1, p2);
         if (!clockwise) {
            a = -a;
         }
         if (debug) {
            if (p2 instanceof IntersectionPoint) {
               int idx = ((IntersectionPoint)p2).contourIndex;
               System.out.println (
                  "fcalc: adding to outside area, mip "+idx + ": " + a);
            }
            else {
               System.out.println ("fcalc: adding to outside area: " + a);
            }
         }
         outsideArea += a;
         return a;
      }

      IntersectionPoint nextEnteringPoint (
         HalfEdge edge, IntersectionPoint pstart, boolean clockwise) {

         EdgeInfo einfo = myEdgeInfos.get (edge.getPrimary());
         IntersectionPoint penter = null;
         if (einfo != null) {
            boolean tailToHead = clockwise;
            if (edge != edge.getPrimary()) {
               tailToHead = !tailToHead;
            }
            int kstart;
            if (pstart != null) {
               kstart = einfo.indexOfMip (pstart);
               if (kstart == -1) {
                  System.out.println (
                     "pstart=" + pstart.contourIndex + ", contour " +
                     getContourIndex(pstart.contour));
                  System.out.println ("face "+myFace.getIndex()+":");
                  printFace(myFace);
                  printFaceMips(myFace);
                  writeErrorFile (/*csg=*/null);
                  throw new InternalErrorException (
                     "Starting point "+pstart.contourIndex+
                     " not located on initial edge " + edge.vertexStr() +
                     " pstart.edge=" + pstart.edge.vertexStr());
               }
            }
            else {
               kstart = tailToHead ? -1 : einfo.numMips();
            }
            if (tailToHead) {
               for (int k=kstart+1; k<einfo.numMips(); k++) {
                  if (einfo.getMip(k).contour == contour) {
                     penter = einfo.getMip(k);
                     break;
                  }
               }
            }
            else {
               for (int k=kstart-1; k>=0; k--) {
                  if (einfo.getMip(k).contour == contour) {
                     penter = einfo.getMip(k);
                     break;
                  }
               }
            }
         }
         return penter;
      }

      void addBoundaryArea (
         IntersectionPoint pexit, IntersectionPoint pold, boolean clockwise) {

         HalfEdge edge = getPointEdge (pexit, myFace);
         if (debug) {
            System.out.println (
               "fcalc: adding boundary begin: pexit="+pexit.contourIndex +
               " edge=" + edge.vertexStr() + " clockwise=" + clockwise);
         }
         
         Point3d vpnt = new Point3d();
         Point3d vpntLast = new Point3d();

         // run around the face along the outside until we find the first
         // entering point on the current contour
         IntersectionPoint penter;
         Point3d plast = pexit;
         while ((penter=nextEnteringPoint(edge, pexit, clockwise)) == null) {
            Vertex3d vtx;
            if (clockwise) {
               vtx = edge.getHead();
               edge = edge.getNext();
            }
            else {
               // for triangular meshes, equivalent to getPrev()
               vtx = edge.getTail();
               edge = edge.getNext().getNext(); 
            }
            vtx.getWorldPoint (vpnt);
            if (debug) {
               System.out.println ("fcalc:   boundary vertex " + vtx.getIndex());
            }
            addOutsideArea (plast, vpnt, clockwise);
            vpntLast.set (vpnt);
            plast = vpntLast;
            pexit = null;
         }
         PolygonalMesh mesh = (PolygonalMesh)myFace.getMesh();
         if (contour.findSegmentFace (penter, mesh) != myFace) {
            System.out.println ("face "+myFace.getIndex()+":");
            printFace(myFace);
            printFaceMips(myFace);
            writeErrorFile (/*csg=*/null);
            throw new InternalErrorException (
               "Next contour boundary point " + penter.contourIndex +
               " not entering face "+myFace.getIndex()+
               " mesh0="+(myFace.getMesh()==myMesh0));
         }
         addOutsideArea (plast, penter, clockwise);
         if (debug) {
            System.out.println (
               "fcalc: adding boundary end: outsideArea=" + outsideArea);
         }
      }
      
      
      void setContour (IntersectionContour c) {
         this.contour = c;
         //this.outsideArea = 0;
      }
   }

   /**
    * Gets a <code>FaceCalculator</code> object for a specified
    * <code>face</code> from <code>map</code>, allocating a new object if one
    * does not yet exist.
    */
   FaceCalculator getFaceCalculator (
      Face face, FaceCalculator[] faceCalcs) {
      FaceCalculator fcalc = faceCalcs[face.getIndex()];
      if (fcalc == null) {
         fcalc = new FaceCalculator(face);
         faceCalcs[face.getIndex()] = fcalc;
      }
      return fcalc;
   }

   /**
    * Finds the penetration region on <code>mesh0</code> that is associated
    * with a single specific contour. As the region is traversed, other
    * contours may be found to be associated with it; these may be determined
    * by querying the {@link PenetrationRegion#getContours} method for the
    * returned region.
    *
    * @param contour contour 
    * @param mesh0 mesh on which the region resides
    * @param mesh1 other mesh which is intersecting <code>mesh0</code>
    * @param clockwise <code>true</code> if intersection contours are
    * oriented clockwise with respect to <code>mesh0</code>
    * @return penetration region associated with <code>contour</code>
    */
   PenetrationRegion findPenetrationRegion (
      IntersectionContour contour, PolygonalMesh mesh0, PolygonalMesh mesh1,
      boolean clockwise) {

      PenetrationRegion region =
         new PenetrationRegion (mesh0, clockwise, myPositionTol);
      Deque<IntersectionContour> contoursToTrace =
         new ArrayDeque<IntersectionContour>();
      region.myContours.add (contour);
      contoursToTrace.offerLast (contour);
      Deque<Vertex3d> verticesToTrace = new ArrayDeque<Vertex3d>();

      FaceCalculator[] faceCalcs = 
         (mesh0 == myMesh0 ? myFaceCalcs0 : myFaceCalcs1);
      boolean[] visitedFaces = new boolean[mesh0.numFaces()];
      // faces containing segments of the region's contours
      boolean[] contourFaces = new boolean[mesh0.numFaces()];

      IntersectionContour c;      
      while ((c = contoursToTrace.pollFirst()) != null) {

         boolean debug = false; //(getContourIndex(c) == 0 && mesh0 == myMesh0);

         int kenter = c.getFirstFaceEntryIndex(mesh0, /*face=*/null);
         if (kenter == -1) {
            // contour is not open and is confined to a single face
            //region.myInsideFaces.add (lastFace);
            Face face = c.findSegmentFace (0, mesh0);
            region.mySingleFace = face;
            c.containingFace = face;
            contourFaces[face.getIndex()] = true;

            FaceCalculator fcalc =
               getFaceCalculator (face, faceCalcs);
            
            fcalc.setContour (c);
            if (!visitedFaces[face.getIndex()]) {
               visitedFaces[face.getIndex()] = true;
               fcalc.clearOutsideArea();
            }           
            for (int i=0; i<c.size(); i++) {
               IntersectionPoint pa = c.get(i);
               IntersectionPoint pb = c.getWrapped(i+1);
               fcalc.addOutsideArea (pa, pb, clockwise);
            }
            region.mySingleFaceArea = -fcalc.outsideArea;
            c.singleFaceArea = region.mySingleFaceArea;
            if (fcalc.outsideArea <= 0) {
               fcalc.outsideArea += face.computeArea();
            }
         }
         else {
            // Go along the contour, looking for face transitions. At each
            // transition, examine the associated edge for adjacent vertices or
            // contours.
            IntersectionPoint pentry = null; // point where the contour enters
                                             // a face
            FaceCalculator fcalc = null;
            Face lastFace = c.findSegmentFace (kenter-1, mesh0);

            int k = kenter;
            for (int i=0; i<c.size(); i++) {
               IntersectionPoint pa = c.getWrapped(k);
               IntersectionPoint pb = c.getWrapped(k+1);                

               Face face = c.findSegmentFace (k, mesh0);

               if (lastFace != face) {
                  boolean headInsideFace;
                  HalfEdge faceEdge;
                  if (face != null) {
                     // we are leaving lastFace and entering face
                     //region.myInsideFaces.add (face);
                     faceEdge = getPointEdge (pa, face);
                     pentry = pa;
                     fcalc = getFaceCalculator (face, faceCalcs);
                     if (fcalc.contour != c) {
                        fcalc.setContour (c);
                     }
                     if (!visitedFaces[face.getIndex()]) {
                        visitedFaces[face.getIndex()] = true;
                        fcalc.clearOutsideArea();
                     }
                     headInsideFace = clockwise;
                  }
                  else {
                     // Last point of an open contour. Choose faceEdge using 
                     // lastFace
                     faceEdge = getPointEdge (pa, lastFace);
                     headInsideFace = !clockwise;
                  }
                  Vertex3d insideVtx;
                  if (headInsideFace) {
                     insideVtx = faceEdge.getHead();
                  }
                  else {
                     insideVtx = faceEdge.getTail();                     
                  }
                  EdgeInfo einfo =
                     myEdgeInfos.get (faceEdge.getPrimary());
                  if (einfo != null && einfo.indexOfMip(pa) != -1) {
                     region.myEdges.add (faceEdge.getPrimary());
                     if (debug) debugMipEdge = faceEdge.vertexStr();
                     IntersectionPoint insideMip = 
                        nearestInsideMip (pa, faceEdge, insideVtx, mesh0);
                     if (debug) {
                        debugMipEdge = ""; // DBG
                        System.out.println (" insideMip=" + insideMip);
                     }

                     if (insideMip == null) {
                        if (region.myVertices.add (insideVtx)) {
                           verticesToTrace.offerLast (insideVtx);
                        }
                     }           
                     else {
                        String rname = getRegionName(region);
                        if (region.myContours.add(insideMip.contour)) {
                           if (regionAddingDebug) {
                              System.out.println (
                                 "added "+getContourIndex(insideMip.contour)+
                                 " to "+rname);
                           }
                           contoursToTrace.offerLast (insideMip.contour);
                        }
                     }
                  }
               }
               if (face != null) {
                  contourFaces[face.getIndex()] = true;
                  fcalc.addOutsideArea (pa, pb, clockwise);
                  Face nextFace = c.findSegmentFace (k+1, mesh0);
                  if (nextFace != face) {
                     // exiting face
                     // compute area contribution for face boundary from exit to
                     // entry
                     fcalc.addBoundaryArea (pb, pentry, clockwise);
                  }
               }
               lastFace = face;
               k = c.getWrappedIndex (k+1);
            }
         }
         Vertex3d vtx;
         while ((vtx = verticesToTrace.pollFirst()) != null) {
            Iterator<HalfEdge> incidentEdges = vtx.getIncidentHalfEdges();
            while (incidentEdges.hasNext()) {
               HalfEdge edge = incidentEdges.next().getPrimary();
               if (region.myEdges.add (edge)) {
                  visitedFaces[edge.getFace().getIndex()] = true;
                  if (edge.opposite != null) {
                     visitedFaces[edge.opposite.getFace().getIndex()] = true;
                  }
                  Vertex3d v = edge.head;
                  if (v == vtx) {
                     v = edge.tail;
                  }
                  IntersectionPoint mip = nearestMipToVertex (edge, vtx, mesh0);
                  if (mip != null) {
                     String rname = getRegionName(region);                     
                     if (region.myContours.add(mip.contour)) {
                        if (regionAddingDebug) {
                           System.out.println (
                              "added (v) "+getContourIndex(mip.contour)+
                              " to "+rname);
                        }
                        contoursToTrace.offerLast (mip.contour);
                     }
                  }
                  else {
                     if (region.myVertices.add (v)) {
                        verticesToTrace.offerLast (v);
                     }                    
                  }
               }
            }
         }
      }
      double regionArea = 0;

      for (int i=0; i<visitedFaces.length; i++) {
      //for (FaceCalculator fcalc : faceCalcMap.values()) {
         if (visitedFaces[i]) {
            Face face = mesh0.getFace(i);
            double faceArea = face.computeArea();
            double insideArea = faceArea;
            FaceCalculator fcalc = faceCalcs[i]; 
            if (fcalc != null) {
               insideArea -= fcalc.outsideArea;
               fcalc.clearOutsideArea();
            }
            regionArea += insideArea;
            // Faces not containing contour segments lie entirely inside the
            // region and so are always added, regardless of their area,
            // since omitting them would create holes.
            if (!contourFaces[i] || hasNonZeroInsideArea (face, insideArea)) {
               region.myFaces.add (face);
            }
         }
      }
      region.setArea (regionArea);
      return region;
   }

   /**
    * Determines if the inside area computed for a face that contains
    * contour segments should be considered non-zero, so that the face is
    * added to the penetration region. If zero area faces are not being
    * removed, this is true if the area is non-negative. Otherwise, the area
    * must exceed an estimate of the round-off error in its computation,
    * given by a small multiple of machine precision times the mesh radius
    * times the face's longest edge length.
    */
   private boolean hasNonZeroInsideArea (Face face, double insideArea) {
      if (!removeZeroAreaFaces) {
         return insideArea >= 0;
      }
      double maxEdgeLen = 0;
      HalfEdge he0 = face.firstHalfEdge();
      HalfEdge he = he0;
      do {
         maxEdgeLen = Math.max (maxEdgeLen, he.length());
         he = he.getNext();
      }
      while (he != he0);
      double tol = AREA_ROUNDOFF_FACTOR*MACHINE_PREC*(myMaxLength/2)*maxEdgeLen;
      return insideArea >= tol;
   }

   /**
    * From a list of regions, find and return those which both contain
    * <code>face</code> and which are not themselves single-face regions.
    */
   ArrayList<PenetrationRegion> getFaceContainingRegions (
      ArrayList<PenetrationRegion> regions, Face face) {

      ArrayList<PenetrationRegion> regionsContainingFace =
         new ArrayList<PenetrationRegion>();

      for (PenetrationRegion r : regions) {
         if (r.mySingleFace == null && r.myFaces.contains (face)) {
            regionsContainingFace.add (r);
         }
      }
      return regionsContainingFace;
   }

   /**
    * Creates a region consisting of and entire mesh. This is used in
    * situations where there is a single-face contour whose "inside" is
    * actually the rest of the mesh.
    */
   PenetrationRegion createWholeMeshRegion (
      PolygonalMesh mesh, boolean clockwise) {
      PenetrationRegion region =
         new PenetrationRegion(mesh, clockwise, myPositionTol);
      region.myVertices.addAll (mesh.getVertices());
      for (Face face : mesh.getFaces()) {
         region.myFaces.add (face);
         HalfEdge he0 = face.firstHalfEdge();
         HalfEdge he = he0;
         do {
            region.myEdges.add (he.getPrimary());
            he = he.getNext();
         }
         while (he != he0);
      }
      region.setArea (mesh.computeArea());
      return region;
   }
   /**
    * For debugging: create a name for a penetration region based on the
    * indices of all its contours surrounded by square brackets.
    */
   private String getRegionName (PenetrationRegion r) {
      String str = "[ ";
      for (IntersectionContour c : r.myContours) {
         str += ""+getContourIndex(c) + " ";
      }
      return str + "]";
   }

   /**
    * Get a test point that is inside a planar contour (with the plane normal
    * given by nrm), for use in testing its relationship with other contours.
    */
   Point3d createTestPoint (
      IntersectionContour c, Vector3d nrm, boolean clockwise) {

      Point3d pt = new Point3d();
      IntersectionPoint p0 = c.get(0);
      IntersectionPoint p1 = null;
      IntersectionPoint p2 = null;

      IntersectionPoint p;
      for (p = p0.next(); p != p0 && p != null; p = p.next()) {
         if (p.distance(p0) > myPositionTol) {
            p1 = p;
            break;
         }
      }
      if (p1 != null) {
         for (p = p1.next(); p != p0 && p != null; p = p.next()) {
            if (LineSegment.distance (p0, p, p1) > myPositionTol) {
               p2 = p;
               break;
            }
         }
      }
      if (p1 == null || p2 == null) {
         // can't find a corner point - just use p0
         return new Point3d (p0);
      }
      else {
         // compute a small point interior to the corner
         Vector3d xprod = new Vector3d();
         Vector3d dir = new Vector3d();
         Vector3d d01 = new Vector3d();
         Vector3d d12 = new Vector3d();
         d01.sub (p1, p0);
         d12.sub (p2, p1);
         xprod.cross (d01, d12);
         if (xprod.dot (nrm) > 0) {
            dir.sub (d12, d01);            
         }
         else {
            dir.sub (d01, d12); 
         }
         if (clockwise) {
            dir.negate();
         }
         Point3d pr = new Point3d(p1);
         pr.scaledAdd (100*myPositionTol,dir);
         return pr;
      }
   }

   /**
    * Given the first <code>numCheck</code> regions of a list
    * <code>nested</code> of single-face nested regions belonging to
    * <code>face</code>, find and return those which are contained within
    * <code>region</code>.
    */
   ArrayList<PenetrationRegion> getContainedRegions (
      PenetrationRegion region, Face face,
      ArrayList<PenetrationRegion> nested,
      int numCheck, boolean clockwise) {

      double dtol = EPS*face.computeCircumference();

      // if (face.getIndex()==2) {
      //    System.out.println ("checking " + getName(region));
      // }

      // The method works as follows: For each of the nested regions being
      // checked, we select a test point that is inside the region.  We then
      // use NearestPolygon3dFeature to find the nearest feature to the test
      // point among all of the polygonal segments formed from the contours of
      // <code>region</code> that cross the face. This nearest feature can then
      // be queried to see if the test point is inside or outside, given the
      // contour orientation specified by <code>clockwiseContour</code>.

      // Create and initialize nearest feature objects for each region of
      // <code>nested</code> being checked.
      NearestPolygon3dFeature[] nearestFeats =
         new NearestPolygon3dFeature[numCheck];
      for (int i=0; i<numCheck; i++) {
         PenetrationRegion r = nested.get(i);
         NearestPolygon3dFeature nfeat = new NearestPolygon3dFeature();
         nearestFeats[i] = nfeat;
         Vector3d nrm = face.getWorldNormal();
         Point3d testp = createTestPoint (r.getFirstContour(), nrm, clockwise);
         nfeat.init (testp, nrm, dtol);
      }
      PolygonalMesh mesh = (PolygonalMesh)face.getMesh();

      // Now find the nearest feature to the test point among all the contours
      // of <code>region</code>:
      for (IntersectionContour c : region.myContours) {
         int csize = c.size();

         // Try to find the first point where the contour enters this face and
         // store its index in kenter:
         int kenter = c.getFirstFaceEntryIndex (mesh, face);
         if (kenter == -1) {
            // kenter was not found, so if lastFace == face, the contour lies
            // entirely within face and so we check the test point against the
            // entire contour.
            if (!c.isClosed()) {
               // Contour should be closed - check so that calling
               // getWrapped(k) will work OK.
               writeErrorFile (/*csg=*/null);
               throw new InternalErrorException (
                  "Contour entirely within face but contour is not closed");
            }
            if (c.findSegmentFace (0, mesh) == face) {
               for (int k=0; k<=csize; k++) {
                  for (int i=0; i<numCheck; i++) {
                     if (k==0) {
                        nearestFeats[i].restart ();
                        nearestFeats[i].advance (c.get(0));
                     }
                     else if (k<csize) {
                        nearestFeats[i].advance (c.getWrapped(k));
                     }
                     else {
                        nearestFeats[i].close ();
                     }
                  }
               }
            }
         }
         else {
            // Starting at kenter, check the test point against those polygonal
            // segments that occur when the contour crosses face:
            int k = kenter;
            Face lastFace = null;
            for (int j=0; j<csize; j++) {
               for (int i=0; i<numCheck; i++) {
                  if (j==0) {
                     // contour c entering face for the first time
                     nearestFeats[i].restart ();
                     nearestFeats[i].advance (c.get(k));
                     lastFace = face;
                  }
                  else {
                     Face segFace = c.findSegmentFace (k, mesh);
                     if (lastFace == face) {
                        // continuing on the face 
                        nearestFeats[i].advance (c.get(k));
                     }
                     else if (segFace == face) {
                        // reentering the face
                        nearestFeats[i].restart ();
                        nearestFeats[i].advance (c.get(k));
                     }
                     else {
                        // not on the face
                     }
                     lastFace = segFace;
                  }
               }
               if (++k == csize) {
                  if (!c.isClosed()) {
                     // end of contour, so we are done
                     break;
                  }
                  k = 0;
               }
            }
         }
      }
      ArrayList<PenetrationRegion> contained =
         new ArrayList<PenetrationRegion>();
      for (int i=0; i<numCheck; i++) {
         NearestPolygon3dFeature nfeat = nearestFeats[i];
         boolean isContained;
         if (nfeat.numVertices() == 1) {
            writeErrorFile (/*csg=*/null);
            throw new InternalErrorException (
               "region's contours intersect face "+face.getIndex()+
               " at only one point.");

            // Former code from when we though it might be possible for a face
            // to interect a mesh at only one point: Then try to use the local
            // intersection geometry around this point (returned by
            // nfeat.getVertex(0)) to determine if the test point is inside or
            // outside the penetration region.

            //isContained = !isPointOutside (
            //   nfeat.getPoint(), face, 
            //   (IntersectionPoint)nfeat.getVertex(0), mesh, 
            //   clockwiseContour, myPositionTol);
         }
         else if (nfeat.isOutside (clockwise) != -1) {
            // XXX should check distance and redo if it is -1
            isContained = (nfeat.isOutside (clockwise) == 0);
         }
         else {
            System.out.println ("isOutside not defined");
            isContained = false;
         }
         if (isContained) {
            contained.add (nested.get(i));
         }
      }
      return contained;
   }

   /**
    * Given a list <code>nested</code> of single-face nested regions belonging
    * to <code>face</code>, find those which are contained within
    * <code>region</code>. Those which are contained are removed from
    * <code>nested</code> and merged with <code>region</code>.
    */
   void addContainedRegions (
      PenetrationRegion region, Face face,
      ArrayList<PenetrationRegion> nested, boolean clockwise) {
      
      if (nested.isEmpty()) {
         return;
      }
      int numCheck = nested.size();
      if (region.mySingleFaceArea > 0) {
         int k = 0;
         // if region is itself a single-faced region, need to check only those
         // nested regions whose area is <= region.mySingleFaceArea.
         while (k < nested.size() &&
                (Math.abs(nested.get(k).mySingleFaceArea) <=
                 region.mySingleFaceArea)) {
            k++;
         }
         numCheck = k;
      }
      if (numCheck == 0) {
         return;
      }
      
      ArrayList<PenetrationRegion> contained =
         getContainedRegions (
            region, face, nested, numCheck, clockwise);
      if (contained.size() > 0) {
         nested.removeAll (contained);
         for (PenetrationRegion r : contained) {
            String rname = getRegionName(region);
            if (region.myContours.add (r.getFirstContour())) {
               region.addArea (r.mySingleFaceArea);
               // if (region.myTestArea < 0) {
               //    System.out.println (
               //       "region.testArea=" + region.myTestArea +
               //       " r.testArea=" + r.myTestArea +
               //       " r.mySingleFaceArea=" + r.mySingleFaceArea);
               // }
               
               if (regionAddingDebug) {
                  System.out.println (
                     "added (nested) " + getContourIndex(r.getFirstContour()) +
                     " to " + rname);
               }
            }
         }
      }
   }

   /**
    * Comparator used to sort single faces regions by area.
    */
   private class RegionAreaComparator implements Comparator<PenetrationRegion> {

      public int compare (PenetrationRegion r0, PenetrationRegion r1) {
         if (r0.mySingleFace != null && r1.mySingleFace != null) {
            double a0 = Math.abs(r0.mySingleFaceArea);
            double a1 = Math.abs(r1.mySingleFaceArea);
            if (a0 < a1) {
               return -1;
            }
            else if (a0 == a1) {
               return 0;
            }
            else {
               return 1;
            }
         }
         else {
            // can't compare; assume equal
            return 0;
         }
      }
   }

   /**
    * Finish processing all the single-face regions associated with a specific
    * face, combining those which border the same region and then adding them
    * to the list <code>regions</code>.
    *
    * @param regions returns the processed region for this face
    * @param face face assiciated with the single-face regions
    * @param singleFaceRegions initial (and uncombined) single-face regions
    * for <code>face</code>
    * @param mesh0 first intersecting mesh
    * @param clockwise <code>true</code> if the intersection contours
    * are oriented clockwise with respect to <code>mesh0</code>
    */  
   void processSingleFaceRegions (
      ArrayList<PenetrationRegion> regions, Face face,
      ArrayList<PenetrationRegion> singleFaceRegions,
      PolygonalMesh mesh0, boolean clockwise) {

      // initially, each single-face face region consists of a closed contour
      // located within its single face. We use the sign of the area of each of
      // these regions to separated them into those which are either "isolated"
      // (postive) or "nested" (negative). Isolated regions surround their own
      // penetration area and may contain nested regions. For nested regions,
      // the penetration area is on their outside.
      ArrayList<PenetrationRegion> nested = new ArrayList<PenetrationRegion>();
      ArrayList<PenetrationRegion> isolated = new ArrayList<PenetrationRegion>();

      int initialRegionsSize = regions.size();
      
      for (PenetrationRegion r : singleFaceRegions) {
         if (r.mySingleFaceArea < 0) {
            nested.add (r);
         }
         else {
            isolated.add (r);
         }
      }

      if (regionAddingDebug) {
         System.out.println (
            "process single face regions for face "+ face.getIndex());
         System.out.println ("nested:");
         for (PenetrationRegion r : nested) {
            System.out.println (" "+ getRegionName(r));
         }
         System.out.println ("isolated:");
         for (PenetrationRegion r : isolated) {
            System.out.println (" "+ getRegionName(r));
         }
      }

      if (isolated.size() > 0) {
         // For each isolated region, find any nested regions that it contains.
         // To prevent a nested region from being included in multiple isolated
         // regions, we sort the regions by increasing area and work from the
         // smallest to the largest.
         if (isolated.size() > 1) {
            Collections.sort (isolated, new RegionAreaComparator());
         }
         if (nested.size() > 1) {
            Collections.sort (nested, new RegionAreaComparator());
         }
         for (PenetrationRegion r : isolated) {
            addContainedRegions (r, face, nested, clockwise);           
            regions.add (r);
         }
      }

      if (nested.size() > 0) {
         // remaining nested regions must belong to face containing regions;
         // i.e., regions that contain <code>face</code> but are not themselves
         // single-face regions.
         ArrayList<PenetrationRegion> faceContainingRegions =
            getFaceContainingRegions (regions, face);
         if (faceContainingRegions.size() == 0) {
            if (initialRegionsSize > 0) {
               writeErrorFile (/*csg=*/null);
               throw new InternalErrorException (
                  "No regions reference a face with nested contours");
            }
            // create a region that contains the whole mesh
            PenetrationRegion r = 
               createWholeMeshRegion (mesh0, clockwise);
            //System.out.println ("creating whole mesh region");
            regions.add (r);
            faceContainingRegions.add (r);
         }
         if (faceContainingRegions.size() == 1) {
            // just one region - add the contours to it
            PenetrationRegion region = faceContainingRegions.get(0);

            for (PenetrationRegion r : nested) {
               String rname = getRegionName(region);
               if (region.myContours.add (r.getFirstContour())) {
                  region.addArea (r.mySingleFaceArea);
                  if (Math.abs(r.mySingleFaceArea+face.computeArea()) <
                      myAreaTol) {
                     // then the nested contour fills the whole face
                     // and so the face should be removed from the region
                     region.myFaces.remove (face);
                  }
                  if (regionAddingDebug) {
                     System.out.println (
                        "added (nested) " + getContourIndex(r.getFirstContour()) +
                        " to single region " + rname);
                  }
               }
            }
         }
         else {
            // multiple regions. Need to determine which nested region
            // belongs to which
            for (PenetrationRegion r : faceContainingRegions) {
               addContainedRegions (r, face, nested, clockwise);
            }
            if (nested.size() > 0) {
               writeErrorFile (/*csg=*/null);
               throw new InternalErrorException (
                  "Cannot find parent regions for some nested regions");
            }
         }
      }
   }

   /**
    * Finds all the regions on mesh0 that are penetrating mesh1.
    *
    * <p>The method works by finding the penetration regions associated with
    * each intersection contour. During the process, some regions may be found
    * to be bordered by more than one contour. These are then removed from
    * further consideration. Some regions may also be determined to lie only on
    * a single face. These are then further processed to see if any are nested
    * inside each other and therefore need to be combined.
    * 
    * @param regions returns the found regions
    * @param contours intersection contours between the two meshes
    * @param mesh0 mesh for which the regions are to be found
    * @param mesh1 other mesh which is intersecting <code>mesh0</code>
    * @param clockwiseContour <code>true</code> if the contours are oriented
    * clockwise with respect to <code>mesh0</code>
    * @return the number of regions found
    */
   int findPenetrationRegions (
      ArrayList<PenetrationRegion> regions,
      ArrayList<IntersectionContour> contours,
      PolygonalMesh mesh0, PolygonalMesh mesh1,
      boolean clockwise) {

      int oldSize = regions.size();
      // contour which have yet to be used for finding regions:
      LinkedList<IntersectionContour> unusedContours = 
         new LinkedList<IntersectionContour>();
      // container to store single-face regions
      LinkedHashMap<Face,ArrayList<PenetrationRegion>> singleFaceRegions =
         new LinkedHashMap<Face,ArrayList<PenetrationRegion>>();

      for (IntersectionContour c : contours) {
         if (c.dividesMesh (mesh0)) {
            unusedContours.add (c);
         }
      }
      while (!unusedContours.isEmpty()) {
         IntersectionContour contour = unusedContours.removeFirst();
         PenetrationRegion region =
            findPenetrationRegion (
               contour, mesh0, mesh1, clockwise);
         // DBG System.out.println ("found region " + getName(region));
         if (region.myContours.size() > 1) {
            // remove other contours associated with the found region from
            // further consideration:
            unusedContours.removeAll (region.myContours);
         }
         if (region.mySingleFace != null) {
            // region is associated with only a single face. It may be bordered
            // by other single-face regions for the same face (which it either
            // contains or which enclose it), but findPenetrationRegion() will
            // not have been able to determine these. Instead, these will need
            // to be determined seperately by processSingleFaceRegions, below.
            Face face = region.mySingleFace;
            if (region.myContours.size() != 1) {
               // verify that findPenetrationRegion() did not find additional
               // contours for the region
               writeErrorFile (/*csg=*/null);
               throw new InternalErrorException (
                  "single-face region has "+region.myContours.size()+
                  " contours instead of 1");
            }
            // Compute the area that the contour encloses on the face.  If
            // there are other contours confined to this face, the area will
            // used to help determine which contour encloses which.

            // Note: there may be a faster way to determine nesting than by
            // computing area. For instance, let (pa,pb) be two points on the
            // contour and nrm be the face normal. Then right = (pb - pa) X
            // defines the right turn direction as the contour moves along the
            // face. Now if inrm is the normal of the face on the other mesh,
            // the contour should be isolated if right.dot (inrm) < 0 for
            // clockwise contours and right.dot (inrm) > 0 for counter
            // clockwise ones.
            // 

            // add this region to the set of single-face regions associated
            // with the same face
            ArrayList<PenetrationRegion> regionsOnFace =
               singleFaceRegions.get(face);
            if (regionsOnFace == null) {
               regionsOnFace = new ArrayList<PenetrationRegion>();
               singleFaceRegions.put(face, regionsOnFace);
            }
            regionsOnFace.add (region);
         }
         else {
            // add to the list of regions
            regions.add (region);
         }
      }

      if (singleFaceRegions.size() > 0) {
         // process any single-face regions
         try {         
            for (Map.Entry<Face,ArrayList<PenetrationRegion>> entry :
                    singleFaceRegions.entrySet()) {
               processSingleFaceRegions (
                  regions, entry.getKey(), entry.getValue(), mesh0, clockwise);
            }
         }
         catch (Exception e) {
            e.printStackTrace(); 
            throw e;
         }
      }
      return regions.size()-oldSize;
   }

   /*
    * Return a HalfEdge of a Face which intersects another Face, and
    * add the new intersection point to the contour. Return null if no HalfEdge
    * of the Face intersects the other Face, or if no intersection point is
    * found that can be added to the contour (duplicate points will be rejected,
    * or the contour may be full). If excludeEdge is specified: - excludeEdge
    * must be a HalfEdge of the Face - only test the other two HalfEdges of
    * this Face for intersection, and return null if neither intersect.
    */
   private HalfEdge differentEdgeIntersectingFace (
      Face face, Face otherFace, HalfEdge excludeEdge, 
      IntersectionContour contour) {
      
      HalfEdge he0 = face.firstHalfEdge();
      boolean edgeOnMesh0 = (otherFace.getMesh() == myMesh1);
      HalfEdge he = he0;
      do {
         if (he != excludeEdge & he != excludeEdge.opposite) {
            if (intersectEdgeFace (he.getPrimary(),
               otherFace, myWorkPoint, edgeOnMesh0)) {
               if (addContourPoint (myWorkPoint, contour)) {
                  Point3d wpnt = new Point3d();
                  if (debug2) {
                     wpnt.set (myWorkPoint);
                     if (debugTBW != null) {
                     }
                  }
                  myWorkPoint = new IntersectionPoint();
                  return he;
               }
            }
         }
         he = he.getNext();
      }
      while (he != he0);
      return null;
      }

   /*
    * Return a HalfEdge of ta Face which intersects the another Face, and
    * add the new intersection point to the contour. Return null if no HalfEdge
    * of the Face intersects the other Face, or if no intersection point is
    * found that can be added to the contour (duplicate points will be rejected,
    * or the contour may be full).
    */
   public HalfEdge edgeIntersectingFace (
      Face face, Face otherFace, 
      IntersectionContour contour) {
      boolean edgeOnMesh0 = (otherFace.getMesh() == myMesh1);
      HalfEdge he0 = face.firstHalfEdge();
      HalfEdge he = he0;
      do {
         if (intersectEdgeFace (he.getPrimary(),
            otherFace, myWorkPoint, edgeOnMesh0)) {
            if (addContourPoint(myWorkPoint, contour)) {
               myWorkPoint = new IntersectionPoint();
               return he;
            }
         }
         he = he.getNext();
      }
      while (he != he0);
      return null;
   }

   static public int numRegularCalls = 0;
   static public int numRobustCalls = 0;
   static public int numEdgeAdds;
   static public int numClosestIntersectionCalls;
   static public int numRobustClosestIntersectionCalls;

   /**
    * Intersects an edge and a face. If there is an intersection, the resulting
    * point is returned in <code>mip</code> and the method returns
    * <code>true</code>.
    * 
    * @param he edge to intersect
    * @param face face to intersect
    * @param mip returns intersection point if there is an intersection
    * @param edgeOnMesh0 if <code>true</code>, indicates that the edge belongs
    * to the first mesh being intersected.
    * @return <code>true</code> if the edge and face intersect.
    */
   private boolean intersectEdgeFace (
      HalfEdge he, Face face, IntersectionPoint mip, boolean edgeOnMesh0) {
      
      // Do an efficient calculation first. If the edge/face pair is too close
      // to degenerate situation to determine intersection correctly, -1 is
      // returned and the computation is performed again using robust
      // predicates.
      
      int intersects = RobustPreds.intersectEdgeTriangle (
         mip, he, face, myMaxLength, edgeOnMesh0, /*worldCoords=*/true);
//      int intersects = face.intersectsEdge (he, mip, myMaxLength);
//      numRegularCalls++;
//      if (intersects == -1) {
//         intersects = 
//            RobustPreds.intersectEdgeFace (he, face, mip, edgeOnMesh0);
//         numRobustCalls++;
//      }
      if (intersects == 0) {
         return false;
      }
      else {
         mip.edge = he;
         mip.face = face;
         mip.intersectionCode = intersects;
         if (edgeOnMesh0) {
            mip.intersectionCode |= IntersectionPoint.FACE_ON_MESH1;
         }
         return true;     
      }
   }

   // Triangulation code:


   private int debugFaceIdx = -1; //148; // 625;
   private int debugOpFaceIdx = -1; //118; //115; //34; // 625;
   private boolean debugMesh0 = false;


}
