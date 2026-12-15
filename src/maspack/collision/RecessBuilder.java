/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.PriorityQueue;

import maspack.collision.SurfaceMeshIntersector;
import maspack.matrix.Matrix3d;
import maspack.matrix.Point3d;
import maspack.matrix.NumericalException;
import maspack.matrix.SVDecomposition3d;
import maspack.matrix.SymmetricMatrix3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.RotationMatrix3d;
import maspack.matrix.Vector2d;
import maspack.matrix.Vector3d;
import maspack.geometry.*;

/**
 * Creates recesses in a mesh A that allow a part with the shape of a mesh B
 * to be inserted into A by translating it along a direction u.
 *
 * <p>The region that must be removed from A is the volume swept out by B as
 * it translates along u into its final position. Viewed in a frame whose z
 * axis is u, this swept volume S is a height field: a point (x, y, z) lies in
 * S iff some point of B lies directly above it. The top of S is formed by the
 * "leading" faces of B (those whose normals satisfy n.u &gt; 0), and its
 * sides are vertical walls dropping from the silhouette of B.
 *
 * <p>S is built in one of two ways (see {@link #setMethod}):
 * <ul>
 * <li>{@link Method#SWEEP} (the default) builds S directly, as the 2.5D
 * envelope of B (see {@link EnvelopeSweep}).
 *
 * <li>{@link Method#UNION} groups the leading faces of B into connected
 * patches, forms a closed "patch solid" for each, from the patch itself,
 * vertical walls dropping from the patch boundary, and a flat bottom cap
 * located below A, and combines the patch solids by CSG union. A patch must
 * project one-to-one onto the plane perpendicular to u. Patches which do
 * not (because they overlap themselves) are partitioned into regions whose
 * faces do not overlap, grown greedily in order of decreasing height so
 * that upper layers are claimed first; faces left entirely hidden beneath
 * earlier regions are discarded.
 * </ul>
 *
 * <p>If a clearance is specified (see {@link #setClearance}), S is then
 * offset outward along its normals by the clearance. The recess is finally
 * formed by subtracting S from A in a single CSG difference.
 *
 * <p>Mesh B is assumed to be closed and outward-facing, and positioned at its
 * final (inserted) location. Both meshes are assumed to be in world
 * coordinates, as given by their mesh-to-world transforms.
 */
public class RecessBuilder {

   private double myClearance = 0;
   private double myMinLeadingCos = 1e-3;
   private boolean myVerbose = false;
   private double myMaxWallEdgeLength = 0;
   private Method myMethod = Method.SWEEP;
   private boolean myPruneLeading = true;

   private SurfaceMeshIntersector myIntersector;

   // maximum miter length, as a multiple of the clearance
   private static final double MAX_MITER = 4.0;

   // working data for the current mesh B, in the local frame where z = u
   private PolygonalMesh myMeshB;
   private HashMap<Face,Integer> myFaceIdxs;
   private Point3d[] myPnts;      // local coordinates of B's vertices
   private boolean[] myLeading;   // whether each face is leading
   private boolean[] myPruned;    // leading faces pruned laterally
   private int myNumPruned;
   // if non-null, bounds {xmin, ymin, zmin, xmax, ymax} (in the local
   // frame) outside of which leading faces are pruned, and A's z range
   private double[] myPruneBox;
   private double myPruneMinA;
   private double myPruneMaxA;
   private double myBottomLevel;  // level at which S was truncated
   private double myLength;       // characteristic length scale
   private double myWallEdgeLen;  // target axial edge length for walls
   private int myNumSplits;
   private int myNumFailedPatches;
   private int myNumCulled;
   private int myPinchVertex = -1; // set when buildTopSurface finds a pinch
   int myNumUnionGroups; // DEBUG
   ArrayList<PolygonalMesh> myDebugUnion = null; // DEBUG
   // DEBUG timing: solids, union, transform, offset, difference (seconds)
   static boolean DEBUG_NO_BACKOFF = false; // DEBUG
   static double DEBUG_RECON_FRAC = 0; // DEBUG
   private int myNumEnvelopeErrors;
   // repair self-intersections in the result
   private boolean myRepairResult = Boolean.getBoolean ("repairResult");
   private int myNumResultSelfIntersections;
   private static final int MAX_REPAIR_PASSES = 8;
   static boolean DEBUG_REPAIR = Boolean.getBoolean ("debugRepair"); // DEBUG
   static int DEBUG_NUM_RECON = 0; // DEBUG
   static double[] DEBUG_TIMES = new double[5]; // DEBUG
      static double[] DEBUG_OFF_TIMES = new double[5]; // DEBUG miter,harm,apply+nrm,selfix,passes
   private int myNumRedundant;   // solids contained in another solid
   private int myNumNotchFills;
   private double myNotchWidth = -1; // if >= 0, overrides the clearance
   private int myNumInverted;    // faces inverted by the clearance offset
   private int myNumInitialInverted; // inverted before backing off
   private int myNumBackedOff;   // vertices whose offset was reduced
   private double myMaxShortfall;
   private int myNumUnresolved;
   private int myNumSelfIntersections;

   /**
    * Method used to build the volume swept by B.
    */
   public enum Method {
      /**
       * Builds the swept volume directly, as the 2.5D envelope of B (see
       * {@link EnvelopeSweep}).
       */
      SWEEP,

      /**
       * Builds a closed solid for each patch of leading faces of B, and
       * combines them by CSG union.
       */
      UNION
   }

   /**
    * Default relative reconditioning tolerance for the intersector.
    */
   public static final double DEFAULT_RECON_TOL = 1e-8;

   public RecessBuilder() {
      myIntersector = new SurfaceMeshIntersector();
      // reconditioning removes the zero-area faces that otherwise appear
      // where edges of the cutting solids pass exactly through edges of A
      myIntersector.setReconditionTol (DEFAULT_RECON_TOL);
   }

   /**
    * Queries the clearance. See {@link #setClearance}.
    *
    * @return clearance
    */
   public double getClearance() {
      return myClearance;
   }

   /**
    * Sets the clearance, which, if positive, is the minimum distance in any
    * direction between B and the recessed body. The swept volume is offset
    * outward along its normals by the clearance before being subtracted
    * from A.
    *
    * @param c clearance
    */
   public void setClearance (double c) {
      myClearance = Math.max (0, c);
   }

   /**
    * Queries the method used to build the volume swept by B. The default
    * is {@link Method#SWEEP}.
    *
    * @return swept volume method
    */
   public Method getMethod() {
      return myMethod;
   }

   /**
    * Sets the method used to build the volume swept by B. See {@link
    * #getMethod}.
    *
    * @param method swept volume method
    */
   public void setMethod (Method method) {
      myMethod = method;
   }

   /**
    * Returns the number of internal errors detected when building the most
    * recent envelope (for {@link Method#SWEEP}). These include faces
    * whose arrangement failed and gaps in the solid's cap. Should be 0.
    *
    * @return number of envelope errors
    */
   public int numEnvelopeErrors() {
      return myNumEnvelopeErrors;
   }

   /**
    * Builds the envelope swept by B, as a closed solid capped at ulow, in
    * world coordinates. Uses the working data for B, which must have been
    * set by {@link #initialize} with the rotation R from frame F to world.
    */
   private PolygonalMesh createEnvelopeSolid (
      RotationMatrix3d R, double ulow) {
      int[][] tris = new int[myMeshB.numFaces()][];
      for (Face face : myMeshB.getFaces()) {
         tris[face.getIndex()] = face.getVertexIndices();
      }
      EnvelopeSweep env =
         new EnvelopeSweep (myPnts, tris, myMinLeadingCos, myPruned);
      // myWallEdgeLen is computed from all of B, whereas env sees only the
      // submesh if B was pruned
      env.setMaxWallEdgeLength (myWallEdgeLen);
      // notches narrower than the clearance, which is applied later, are
      // filled
      env.setNotchWidth (myNotchWidth >= 0 ? myNotchWidth : myClearance);
      PolygonalMesh U = env.createSolid (ulow, /*closed=*/true);
      myNumNotchFills = env.numNotchFills();
      U.transform (new RigidTransform3d (new Vector3d(), R));
      myNumEnvelopeErrors =
         env.numSplitFailures() + env.numOverlapErrors() +
         env.numCapFailures();
      if (myVerbose && myNumEnvelopeErrors > 0) {
         System.out.println (
            "RecessBuilder: envelope errors: split " + env.numSplitFailures()+
            ", overlap " + env.numOverlapErrors() +
            ", cap " + env.numCapFailures());
      }
      return U;
   }

   /**
    * Queries the minimum value of n.u for a face of B to be considered
    * leading. Faces with smaller values are nearly parallel to u and are
    * ignored, since their projection onto the plane perpendicular to u is
    * negligible.
    *
    * @return minimum cosine for leading faces
    */
   public double getMinLeadingCos() {
      return myMinLeadingCos;
   }

   /**
    * Sets the minimum value of n.u for a face to be considered leading.
    * See {@link #getMinLeadingCos}.
    *
    * @param cos minimum cosine for leading faces
    */
   public void setMinLeadingCos (double cos) {
      myMinLeadingCos = cos;
   }

   /**
    * Enables diagnostic printing.
    *
    * @param enable if {@code true}, enables diagnostic printing
    */
   public void setVerbose (boolean enable) {
      myVerbose = enable;
   }

   /**
    * Returns the intersector used for CSG operations.
    *
    * @return CSG intersector
    */
   public SurfaceMeshIntersector getIntersector() {
      return myIntersector;
   }

   /**
    * Returns the number of boundary notches filled by the most recent call
    * to {@link #createRecess} or {@link #createSweptSolids}. A notch is
    * filled when it is narrow enough to be covered by the clearance offset
    * anyway.
    *
    * @return number of notch fills
    */
   public int numNotchFills() {
      return myNumNotchFills;
   }

   /**
    * Queries the maximum notch width used for filling boundary notches. See
    * {@link #setNotchWidth}.
    *
    * @return maximum notch width, or a negative value if the clearance is
    * used
    */
   public double getNotchWidth() {
      return myNotchWidth;
   }

   /**
    * Sets the maximum notch width used for filling boundary notches. A
    * notch is filled if every point of it lies within this distance of the
    * original boundary, and the boundary turns sharply there. If {@code w}
    * is negative (the default), the clearance is used instead.
    *
    * @param w maximum notch width, or a negative value to use the default
    */
   public void setNotchWidth (double w) {
      myNotchWidth = w;
   }

   /**
    * Queries the maximum axial edge length used when subdividing the walls of
    * the patch solids. A value {@code <= 0} (the default) means that the
    * mean edge length of B is used instead.
    *
    * @return maximum axial wall edge length
    */
   public double getMaxWallEdgeLength() {
      return myMaxWallEdgeLength;
   }

   /**
    * Sets the maximum axial edge length used when subdividing the walls of
    * the patch solids. See {@link #getMaxWallEdgeLength}.
    *
    * @param len maximum axial wall edge length
    */
   public void setMaxWallEdgeLength (double len) {
      myMaxWallEdgeLength = len;
   }

   /**
    * Queries whether leading faces of B that lie laterally outside A are
    * pruned. See {@link #setPruneLeadingFaces}.
    *
    * @return {@code true} if leading faces are pruned
    */
   public boolean getPruneLeadingFaces() {
      return myPruneLeading;
   }

   /**
    * Sets whether {@link #createRecess} prunes leading faces of B that lie
    * outside A. In a frame whose z axis is u, the volume swept by a face
    * extends only in -z, so a face cannot reach A if it lies entirely to
    * the side of A or below it. A leading face is therefore pruned if
    * neither it nor any leading face sharing one of its vertices overlaps
    * A's bounding box in x and y and reaches above its bottom in z, with
    * the box enlarged by the maximum growth due to the clearance offset and
    * notch filling. Faces of B away from the remaining leading faces are
    * then discarded, and the truncation level is raised to just below A
    * and the remaining faces. The recess is unchanged, apart from round-off
    * level changes due to the different discretization of the walls of the
    * swept volume. Pruning saves considerable time when B is much larger
    * than A. The default is {@code true}.
    *
    * @param enable if {@code true}, leading faces are pruned
    */
   public void setPruneLeadingFaces (boolean enable) {
      myPruneLeading = enable;
   }

   /**
    * Returns the number of leading faces of B that were pruned by the most
    * recent call to {@link #createRecess}. See {@link
    * #setPruneLeadingFaces}.
    *
    * @return number of pruned leading faces
    */
   public int numPrunedFaces() {
      return myNumPruned;
   }

   /**
    * Returns the number of patch solids that were skipped by the most recent
    * call to {@link #createRecess} because their bounding boxes did not
    * overlap that of A.
    *
    * @return number of culled patch solids
    */
   public int numCulledSolids() {
      return myNumCulled;
   }

   /**
    * Returns the number of patch solids discarded by the most recent call
    * to {@link #createRecess} or {@link #createSweptSolids} because they
    * were contained in another patch solid.
    *
    * @return number of redundant solids
    */
   public int numRedundantSolids() {
      return myNumRedundant;
   }

   /**
    * Returns the number of patch bisections performed by the most recent
    * call to {@link #createSweptSolids}.
    *
    * @return number of patch bisections
    */
   public int numSplits() {
      return myNumSplits;
   }

   /**
    * Returns the number of single-face patches which failed the projection
    * test in the most recent call to {@link #createSweptSolids}. This should
    * normally be 0.
    *
    * @return number of failed single-face patches
    */
   public int numFailedPatches() {
      return myNumFailedPatches;
   }

   /**
    * Returns the number of faces of the swept volume that were inverted by
    * the clearance offset in the most recent call to {@link #createRecess}.
    *
    * @return number of inverted faces
    */
   public int numInvertedFaces() {
      return myNumInverted;
   }

   /**
    * Returns the number of faces of the swept volume that the full
    * clearance offset would have inverted, before any vertex displacements
    * were backed off, in the most recent call to {@link #createRecess}.
    *
    * @return number of initially inverted faces
    */
   public int numInitialInvertedFaces() {
      return myNumInitialInverted;
   }

   /**
    * Returns the number of vertices whose clearance offset was reduced to
    * avoid inverted faces in the most recent call to {@link #createRecess}.
    *
    * @return number of backed off vertices
    */
   public int numBackedOffVertices() {
      return myNumBackedOff;
   }

   /**
    * Returns the largest amount by which a vertex's clearance offset was
    * reduced to avoid inverted faces in the most recent call to {@link
    * #createRecess}. Near such vertices, the clearance may be less than
    * requested by up to this amount.
    *
    * @return maximum offset shortfall
    */
   public double getMaxShortfall() {
      return myMaxShortfall;
   }

   /**
    * Returns the number of vertices of the swept volume whose clearance offset
    * could not be determined from their face normals (such as fin tips),
    * and were instead displaced by interpolation, in the most recent call
    * to {@link #createRecess} with a positive clearance.
    *
    * @return number of interpolated vertices
    */
   public int numUnresolvedVertices() {
      return myNumUnresolved;
   }

   /**
    * Returns the number of pairs of non-adjacent faces of the offset swept
    * volume that still intersect each other after backing off, in the most
    * recent call to {@link #createRecess} with a positive clearance. This
    * should normally be 0.
    *
    * @return number of self-intersecting face pairs
    */
   public int numSelfIntersections() {
      return myNumSelfIntersections;
   }

   /**
    * Queries whether self-intersections in the mesh returned by {@link
    * #createRecess} are repaired. See {@link #setRepairResult}.
    *
    * @return {@code true} if self-intersections are repaired
    */
   public boolean getRepairResult() {
      return myRepairResult;
   }

   /**
    * Sets whether self-intersections in the mesh returned by {@link
    * #createRecess} are repaired, using {@link #repairSelfIntersections}.
    * The CSG operations can occasionally create small self-intersections
    * where the recess surface meets the surface of A.
    *
    * @param enable if {@code true}, self-intersections are repaired
    */
   public void setRepairResult (boolean enable) {
      myRepairResult = enable;
   }

   /**
    * Returns the number of self-intersecting face pairs left in the mesh
    * returned by the most recent call to {@link #createRecess}, if
    * self-intersections are being repaired (see {@link #setRepairResult});
    * otherwise returns 0.
    *
    * @return number of self-intersecting face pairs remaining
    */
   public int numResultSelfIntersections() {
      return myNumResultSelfIntersections;
   }

   /**
    * Repairs self-intersections in a closed triangular mesh. Faces that
    * cross other faces, or that touch a non-manifold vertex, are removed,
    * together with the surrounding faces out to a number of vertex rings
    * that grows with each pass. The holes are then filled by triangulations
    * that minimize the maximum dihedral angle, then the area. Passes repeat
    * until no crossings remain or {@code maxPasses} is reached.
    *
    * @param mesh mesh to repair; modified in place
    * @param maxPasses maximum number of passes
    * @return number of self-intersecting face pairs remaining
    */
   public static int repairSelfIntersections (
      PolygonalMesh mesh, int maxPasses) {
      return repairSelfIntersections (mesh, maxPasses, null, 0);
   }

   /**
    * Implements {@link #repairSelfIntersections(PolygonalMesh,int)}. If U0
    * is not null, each fill patch is refined and pushed to be at least d
    * outside U0, so that it does not cut into the clearance.
    */
   static int repairSelfIntersections (
      PolygonalMesh mesh, int maxPasses, PolygonalMesh U0, double d) {
      if (!mesh.isTriangular()) {
         mesh.triangulate();
      }
      for (int pass=0; pass<maxPasses; pass++) {
         LinkedHashSet<Face> bad = new LinkedHashSet<>();
         for (Face[] pair : findSelfIntersections (mesh)) {
            bad.add (pair[0]);
            bad.add (pair[1]);
         }
         PolygonalMeshCheck chk = new PolygonalMeshCheck();
         chk.check (mesh, false);
         for (Vertex3d v : chk.getNonManifoldVertices()) {
            Iterator<HalfEdge> it = v.getIncidentHalfEdges();
            while (it.hasNext()) {
               bad.add (it.next().getFace());
            }
         }
         if (bad.size() == 0) {
            return 0;
         }
         int ngrow = Math.min (pass, 3);
         for (int g=0; g<ngrow; g++) {
            ArrayList<Face> add = new ArrayList<>();
            for (Face f : bad) {
               for (Vertex3d v : f.getVertices()) {
                  Iterator<HalfEdge> it = v.getIncidentHalfEdges();
                  while (it.hasNext()) {
                     add.add (it.next().getFace());
                  }
               }
            }
            bad.addAll (add);
         }
         if (DEBUG_REPAIR) { // DEBUG
            System.out.printf ("  repair pass %d: grow %d removed %d%n", pass, ngrow, bad.size());
         }
         mesh.removeFaces (new ArrayList<>(bad));
         mesh.removeDisconnectedVertices();
         int nf0 = mesh.numFaces();
         fillHolesDP (mesh, 0, null);
         if (U0 != null && d > 0) {
            ArrayList<Face> patch = new ArrayList<>();
            for (int fi=nf0; fi<mesh.numFaces(); fi++) {
               patch.add (mesh.getFace (fi));
            }
            guardPatch (
               mesh, patch, U0, d, d, Double.POSITIVE_INFINITY);
         }
      }
      return findSelfIntersections (mesh).size();
   }

   /**
    * Repairs self-intersections in the result, if enabled.
    */
   private PolygonalMesh finishResult (PolygonalMesh result) {
      return finishResult (result, null);
   }

   /**
    * Repairs self-intersections in the result, if enabled. If U0 is not
    * null, it is the solid swept by B, in world coordinates, and the repair
    * patches are kept at least the clearance outside it.
    */
   private PolygonalMesh finishResult (
      PolygonalMesh result, PolygonalMesh U0) {
      myNumResultSelfIntersections = 0;
      if (myRepairResult) {
         int nfound = findSelfIntersections (result).size();
         if (nfound > 0) {
            myNumResultSelfIntersections = repairSelfIntersections (
               result, MAX_REPAIR_PASSES, U0, U0 != null ? myClearance : 0);
         }
         if (myVerbose) {
            System.out.println (
               "RecessBuilder: result self-intersections " + nfound +
               ", after repair " + myNumResultSelfIntersections);
         }
      }
      return result;
   }

   /**
    * Creates a recess in mesh A that allows mesh B to be inserted by
    * translating it along u. Mesh B should be positioned at its final
    * location. The returned mesh is a new mesh, in world coordinates.
    *
    * @param meshA mesh in which the recess is to be formed
    * @param meshB mesh describing the inserted part, at its final location
    * @param u direction along which B moves when it is inserted
    * @return mesh A with the recess removed
    */
   public PolygonalMesh createRecess (
      PolygonalMesh meshA, PolygonalMesh meshB, Vector3d u) {

      Vector3d dir = new Vector3d (u);
      dir.normalize();
      double ulow = computeBottomLevel (meshA, meshB, dir);
      myNumInverted = 0;
      myNumInitialInverted = 0;
      myNumBackedOff = 0;
      myMaxShortfall = 0;
      myNumUnresolved = 0;
      myNumSelfIntersections = 0;
      return doCreateRecess (meshA, meshB, dir, ulow);
   }

   /**
    * Implements {@link #createRecess}.
    */
   private PolygonalMesh doCreateRecess (
      PolygonalMesh meshA, PolygonalMesh meshB, Vector3d dir, double ulow) {

      java.util.Arrays.fill (DEBUG_TIMES, 0); // DEBUG
      long t0 = System.nanoTime(); // DEBUG
      myNumCulled = 0;
      myNumEnvelopeErrors = 0;
      Point3d amin = new Point3d();
      Point3d amax = new Point3d();
      meshA.getWorldBounds (amin, amax);
      Point3d smin = new Point3d();
      Point3d smax = new Point3d();
      PolygonalMesh U = null;
      ArrayList<PolygonalMesh> solids;
      myPruneBox = null;
      if (myPruneLeading) {
         RotationMatrix3d R = new RotationMatrix3d();
         R.setZDirection (dir);
         // the offset, and notch filling before it, grow S laterally by at
         // most this amount. A small tolerance is added.
         double notchWidth = (myNotchWidth >= 0 ? myNotchWidth : myClearance);
         double pad =
            MAX_MITER*myClearance + notchWidth + 1e-8*meshA.computeRadius();
         myPruneBox = computePruneBox (meshA, R, pad);
      }
      try {
         if (myMethod == Method.SWEEP) {
            // sets the working data (myLength, etc.) used below
            RotationMatrix3d R = new RotationMatrix3d();
            R.setZDirection (dir);
            initialize (meshB, R);
            if (!anyLeading()) {
               return meshA.copy();
            }
            U = createEnvelopeSolid (R, setBottomLevel (ulow));
            solids = new ArrayList<>();
            solids.add (U);
         }
         else {
            solids = createSweptSolids (meshB, dir, ulow);
         }
      }
      finally {
         myPruneBox = null;
      }
      // the level may have been raised if B was pruned
      ulow = myBottomLevel;
      DEBUG_TIMES[0] = 1e-9*(System.nanoTime()-t0); // DEBUG
      t0 = System.nanoTime(); // DEBUG
      // Solids are culled only if they lie entirely outside A laterally.
      // Solids lying above A are kept unless all solids do, since otherwise
      // the union, and hence its offset, would change as B is inserted.
      // the offset can grow the solids by up to this amount
      double grow = MAX_MITER*myClearance;
      boolean anyReachesA = false;
      for (int i=0; i<solids.size(); i++) {
         solids.get(i).getWorldBounds (smin, smax);
         if (smin.z <= amax.z+grow && smax.z >= amin.z-grow) {
            anyReachesA = true;
         }
      }
      if (!anyReachesA) {
         myNumCulled = solids.size();
         return meshA.copy();
      }
      ArrayList<PolygonalMesh> kept = new ArrayList<>();
      for (int i=0; i<solids.size(); i++) {
         PolygonalMesh solid = solids.get(i);
         solid.getWorldBounds (smin, smax);
         if (smin.x > amax.x+grow || smax.x < amin.x-grow ||
             smin.y > amax.y+grow || smax.y < amin.y-grow) {
            myNumCulled++;
            continue;
         }
         kept.add (solid);
      }
      if (kept.size() == 0) {
         return meshA.copy();
      }
      if (myMethod == Method.UNION) {
         U = unionSolids (kept);
      }
      DEBUG_TIMES[1] = 1e-9*(System.nanoTime()-t0); // DEBUG
      t0 = System.nanoTime(); // DEBUG
      // work in a frame F whose z axis is -u, so that leading faces face -z
      RigidTransform3d TFW = new RigidTransform3d();
      Vector3d zdir = new Vector3d();
      zdir.negate (dir);
      TFW.R.setZDirection (zdir);
      if (myDebugUnion != null) { // DEBUG
         myDebugUnion.add (U.copy());
      }
      U.inverseTransform (TFW);
      // The cap of U at the plane p.u = ulow lies clear of A, and so does
      // not affect R. It is removed, so that it is not offset and its
      // normal does not enter the miters of the rim vertices. The open
      // boundary that remains also lies clear of A, so it is never
      // involved in the CSG difference.
      ArrayList<Face> capFaces = removeCap (U, -ulow);
      // U is not clipped to A, and solids above A are not culled, so that
      // in the frame of B, U (and hence its offset) does not change as B is
      // inserted, except far above A
      double[] arng = new double[6];
      computeFrameBounds (meshA, TFW, arng);
      myFrameTopA = arng[5]; // DEBUG
      double offsetExtra = 0; // DEBUG
      if (myClearance > 0 && DEBUG_RECON_FRAC > 0) { // DEBUG
         U.triangulate();
         MeshReconditioner recon =
            new MeshReconditioner (DEBUG_RECON_FRAC*myClearance);
         DEBUG_NUM_RECON = recon.recondition (U);
         offsetExtra = DEBUG_RECON_FRAC*myClearance;
      }
      else if (myClearance > 0) {
         // CSG can create (near) zero-area faces, whose normals are
         // undefined and which can then never pass the inversion test
         U.triangulate();
         MeshReconditioner.recondition (U, MIN_ALT_FRAC*myClearance);
      }
      if (myDebugUnion != null) { // DEBUG
         PolygonalMesh c = U.copy(); c.transform (TFW); myDebugUnion.add (c);
      }
      DEBUG_TIMES[2] = 1e-9*(System.nanoTime()-t0); // DEBUG
      t0 = System.nanoTime(); // DEBUG
      PolygonalMesh Upre = (DEBUG_POSTOFF_FUNC != null ? U.copy() : null); // DEBUG
      // swept solid, in world coordinates, used to guard result repairs
      PolygonalMesh Usweep = null;
      if (myRepairResult && myClearance > 0) {
         Usweep = U.copy();
         Usweep.transform (TFW);
      }
      if (myClearance > 0) {
         myNumInverted = offsetIsotropic (U, myClearance+offsetExtra);
      }
      if (DEBUG_POSTOFF_FUNC != null) { // DEBUG
         restoreCap (U, capFaces, myClearance);
         U = DEBUG_POSTOFF_FUNC.apply (Upre, U);
      }
      DEBUG_TIMES[3] = 1e-9*(System.nanoTime()-t0); // DEBUG
      U.transform (TFW);
      if (myDebugUnion != null) { // DEBUG
         myDebugUnion.add (U.copy());
      }
      if (myVerbose) {
         System.out.println (
            "RecessBuilder: union faces " + U.numFaces() +
            ", closed/manifold " + U.isClosed() + "/" + U.isManifold() +
            ", inverted faces " + myNumInverted);
      }
      t0 = System.nanoTime(); // DEBUG
      PolygonalMesh result = myIntersector.findDifference01 (meshA, U);
      DEBUG_TIMES[4] = 1e-9*(System.nanoTime()-t0); // DEBUG
      if (result == null) {
         throw new IllegalStateException ("CSG difference with union failed");
      }
      return finishResult (result, Usweep);
   }

   /**
    * Removes from U (expressed in frame F) the faces that lie in the cap
    * plane z = zcap and face +z, along with any vertices left unused.
    */
   private static ArrayList<Face> removeCap (PolygonalMesh U, double zcap) {
      double tol = 1e-8*U.computeRadius();
      ArrayList<Face> cap = new ArrayList<>();
      Vector3d nrm = new Vector3d();
      for (Face f : U.getFaces()) {
         f.computeNormal (nrm);
         if (nrm.z < 1-1e-8) {
            continue;
         }
         boolean onCap = true;
         for (Vertex3d v : f.getVertices()) {
            if (Math.abs (v.getPosition().z - zcap) > tol) {
               onCap = false;
               break;
            }
         }
         if (onCap) {
            cap.add (f);
         }
      }
      U.removeFaces (cap);
      U.removeDisconnectedVertices();
      return cap;
   }

   /**
    * DEBUG: adds back to U the cap faces removed by removeCap. Cap vertices
    * still in U (i.e., on the rim) are reused, and the others are added
    * displaced by d along +z.
    */
   private static void restoreCap (
      PolygonalMesh U, ArrayList<Face> cap, double d) {
      HashSet<Vertex3d> inU = new HashSet<>(U.getVertices());
      HashMap<Vertex3d,Vertex3d> map = new HashMap<>();
      int nrim = 0, nnew = 0;
      for (Face f : cap) {
         Vertex3d[] vtxs = new Vertex3d[f.numVertices()];
         for (int k=0; k<vtxs.length; k++) {
            Vertex3d v = f.getVertex(k);
            Vertex3d w = map.get (v);
            if (w == null) {
               if (inU.contains (v)) {
                  w = v;
                  nrim++;
               }
               else {
                  Point3d p = new Point3d (v.getPosition());
                  p.z += d;
                  w = U.addVertex (p);
                  nnew++;
               }
               map.put (v, w);
            }
            vtxs[k] = w;
         }
         U.addFace (vtxs);
      }
      System.out.printf (
         "  restoreCap: faces %d rim verts %d new verts %d closed %b%n",
         cap.size(), nrim, nnew, U.isClosed());
   }

   /**
    * Computes the bounds {xmin, ymin, zmin, xmax, ymax, zmax} of a mesh's
    * world vertex positions, expressed in frame F.
    */
   private static void computeFrameBounds (
      PolygonalMesh mesh, RigidTransform3d TFW, double[] rng) {
      for (int i=0; i<3; i++) {
         rng[i] = Double.POSITIVE_INFINITY;
         rng[i+3] = Double.NEGATIVE_INFINITY;
      }
      Point3d p = new Point3d();
      for (Vertex3d v : mesh.getVertices()) {
         v.getWorldPoint (p);
         p.inverseTransform (TFW);
         for (int i=0; i<3; i++) {
            rng[i] = Math.min (rng[i], p.get(i));
            rng[i+3] = Math.max (rng[i+3], p.get(i));
         }
      }
   }

   // faces whose normals turn by more than about 87 degrees
   // under the offset are treated as inverted, and their vertices are
   // backed off, up to a maximum number of iterations
   private static final double BACKOFF_COS = 0.05;
   // minimum turn at a boundary notch for it to be filled; zigzag notches
   // turn sharply, while smooth concave boundaries turn only slightly at
   // each vertex
   private static final double MIN_NOTCH_TURN = Math.toRadians (45);
   // faces of the union thinner than this fraction of the clearance are
   // removed before it is offset
   static double MIN_ALT_FRAC = 1e-4; // DEBUG non-final
   private static final int MAX_BACKOFF_ITERS = 40;
   // over-relaxation factor, relative convergence tolerance,
   // and maximum iterations for the harmonic interpolation of the offset
   private static final double HARMONIC_SOR = 1.85;
   private static final double HARMONIC_TOL = 1e-6;
   private static final int HARMONIC_MAX_ITERS = 5000;

   static int DEBUG_NRM_MODE = 0; // DEBUG
   static int DEBUG_NRM_PASSES = 1; // DEBUG
   static double DEBUG_AREA_FRAC = 0.1; // DEBUG

   /**
    * Experimental alternatives for the per-vertex clearance displacements,
    * using area-weighted face normals. Mode 1: area-weighted least-squares
    * miter. Mode 2: area-weighted vertex normals, smoothed over neighboring
    * vertices, giving the direction. In both cases, the displacement is then
    * scaled so that n.x >= d for each adjacent face whose area is at least
    * DEBUG_AREA_FRAC times the largest adjacent face area.
    */
   private void computeWeightedDisplacements (
      PolygonalMesh U, double d, Vector3d[] disp, boolean[] fixed) {
      int nv = U.numVertices();
      ArrayList<ArrayList<Face>> vfaces = new ArrayList<>(nv);
      for (int i=0; i<nv; i++) {
         vfaces.add (new ArrayList<>());
      }
      int nf = U.numFaces();
      Vector3d[] fn = new Vector3d[nf];
      double[] fa = new double[nf];
      for (Face f : U.getFaces()) {
         fn[f.getIndex()] = new Vector3d();
         f.computeNormal (fn[f.getIndex()]);
         fa[f.getIndex()] = f.computeArea();
         for (Vertex3d v : f.getVertices()) {
            vfaces.get(v.getIndex()).add (f);
         }
      }
      Vector3d[] dir = new Vector3d[nv];
      if (DEBUG_NRM_MODE == 1) {
         Matrix3d M = new Matrix3d();
         Vector3d b = new Vector3d();
         Vector3d sv = new Vector3d();
         Vector3d col = new Vector3d();
         SVDecomposition3d svd = new SVDecomposition3d();
         for (int i=0; i<nv; i++) {
            dir[i] = new Vector3d();
            if (vfaces.get(i).isEmpty()) {
               continue;
            }
            M.setZero();
            b.setZero();
            for (Face f : vfaces.get(i)) {
               Vector3d n = fn[f.getIndex()];
               double a = fa[f.getIndex()];
               Matrix3d nn = new Matrix3d();
               nn.outerProduct (n, n);
               nn.scale (a);
               M.add (nn);
               b.scaledAdd (a*d, n);
            }
            pinvSolve (svd, M, b, 1e-6, dir[i]);
         }
      }
      else {
         // area-weighted vertex normals, then smoothing passes over
         // neighbors (weighted by vertex area)
         double[] varea = new double[nv];
         for (int i=0; i<nv; i++) {
            dir[i] = new Vector3d();
            for (Face f : vfaces.get(i)) {
               dir[i].scaledAdd (fa[f.getIndex()], fn[f.getIndex()]);
               varea[i] += fa[f.getIndex()]/3;
            }
            if (dir[i].norm() > 0) {
               dir[i].normalize();
            }
         }
         for (int pass=0; pass<DEBUG_NRM_PASSES; pass++) {
            Vector3d[] next = new Vector3d[nv];
            for (int i=0; i<nv; i++) {
               next[i] = new Vector3d();
               next[i].scaledAdd (varea[i], dir[i]);
               HashSet<Integer> nb = new HashSet<>();
               for (Face f : vfaces.get(i)) {
                  for (Vertex3d w : f.getVertices()) {
                     nb.add (w.getIndex());
                  }
               }
               nb.remove (i);
               for (int j : nb) {
                  next[i].scaledAdd (varea[j], dir[j]);
               }
               if (next[i].norm() > 0) {
                  next[i].normalize();
               }
            }
            dir = next;
         }
         for (int i=0; i<nv; i++) {
            dir[i].scale (d);
         }
      }
      // scale so that the significant adjacent faces move by at least d
      for (int i=0; i<nv; i++) {
         Vector3d x = dir[i];
         disp[i] = x;
         if (vfaces.get(i).isEmpty() || x.norm() == 0) {
            continue;
         }
         double amax = 0;
         for (Face f : vfaces.get(i)) {
            amax = Math.max (amax, fa[f.getIndex()]);
         }
         double minProj = Double.POSITIVE_INFINITY;
         for (Face f : vfaces.get(i)) {
            if (fa[f.getIndex()] >= DEBUG_AREA_FRAC*amax) {
               minProj = Math.min (minProj, fn[f.getIndex()].dot (x));
            }
         }
         if (minProj < 0.3*d) {
            x.setZero();
            continue;
         }
         if (minProj < d) {
            x.scale (d/minProj);
         }
         double mag = x.norm();
         if (mag > MAX_MITER*d) {
            x.scale (MAX_MITER*d/mag);
         }
         fixed[i] = true;
      }
   }

   /**
    * Partitions solids into groups whose members have pairwise disjoint
    * bounding boxes, and combines each group into a single mesh with
    * disconnected components. Solids are assigned greedily, each to the
    * first group containing no solid whose bounding box overlaps its own.
    */
   private ArrayList<PolygonalMesh> groupDisjointSolids (
      ArrayList<PolygonalMesh> solids) {
      int ns = solids.size();
      Point3d[] bmin = new Point3d[ns];
      Point3d[] bmax = new Point3d[ns];
      double size = 0;
      for (int i=0; i<ns; i++) {
         bmin[i] = new Point3d();
         bmax[i] = new Point3d();
         solids.get(i).getWorldBounds (bmin[i], bmax[i]);
         size = Math.max (size, bmin[i].distance (bmax[i]));
      }
      // boxes closer than this are treated as overlapping
      double gap = 1e-8*size;
      ArrayList<ArrayList<Integer>> groups = new ArrayList<>();
      for (int i=0; i<ns; i++) {
         ArrayList<Integer> dest = null;
         for (ArrayList<Integer> group : groups) {
            boolean disjoint = true;
            for (int j : group) {
               if (bmin[i].x <= bmax[j].x+gap && bmax[i].x >= bmin[j].x-gap &&
                   bmin[i].y <= bmax[j].y+gap && bmax[i].y >= bmin[j].y-gap &&
                   bmin[i].z <= bmax[j].z+gap && bmax[i].z >= bmin[j].z-gap) {
                  disjoint = false;
                  break;
               }
            }
            if (disjoint) {
               dest = group;
               break;
            }
         }
         if (dest == null) {
            dest = new ArrayList<>();
            groups.add (dest);
         }
         dest.add (i);
      }
      ArrayList<PolygonalMesh> meshes = new ArrayList<>();
      for (ArrayList<Integer> group : groups) {
         if (group.size() == 1) {
            meshes.add (solids.get(group.get(0)));
         }
         else {
            PolygonalMesh mesh = new PolygonalMesh();
            for (int j : group) {
               mesh.addMesh (solids.get(j), /*respectTransforms=*/true);
            }
            meshes.add (mesh);
         }
      }
      return meshes;
   }

   /**
    * Removes from a closed mesh any connected components with (nearly) zero
    * volume, which CSG can leave behind where the surfaces of its inputs
    * coincide.
    */
   private PolygonalMesh removeDegenerateComponents (PolygonalMesh mesh) {
      PolygonalMesh[] comps = mesh.partitionIntoConnectedMeshes();
      if (comps == null || comps.length < 2) {
         return mesh;
      }
      Point3d pmin = new Point3d();
      Point3d pmax = new Point3d();
      mesh.getLocalBounds (pmin, pmax);
      double size = pmin.distance (pmax);
      PolygonalMesh result = new PolygonalMesh();
      int nremoved = 0;
      for (PolygonalMesh comp : comps) {
         if (Math.abs (comp.computeVolume()) <= 1e-10*size*size*size) {
            nremoved++;
         }
         else {
            result.addMesh (comp);
         }
      }
      return nremoved > 0 ? result : mesh;
   }

   /**
    * Computes the union of a set of closed solids. Solids with disjoint
    * bounding boxes are first combined into multi-component meshes (see
    * {@link #groupDisjointSolids}), and these are then unioned pairwise, as
    * a balanced tree, so that each face takes part in O(log n) unions.
    */
   static java.util.function.Function<ArrayList<PolygonalMesh>,PolygonalMesh>
      DEBUG_UNION_FUNC = null; // DEBUG

   private PolygonalMesh unionSolids (ArrayList<PolygonalMesh> solids) {
      if (DEBUG_UNION_FUNC != null) { // DEBUG
         return removeDegenerateComponents (DEBUG_UNION_FUNC.apply (solids));
      }
      ArrayList<PolygonalMesh> meshes = groupDisjointSolids (solids);
      myNumUnionGroups = meshes.size(); // DEBUG
      while (meshes.size() > 1) {
         ArrayList<PolygonalMesh> next = new ArrayList<>();
         for (int i=0; i<meshes.size(); i+=2) {
            if (i+1 < meshes.size()) {
               PolygonalMesh U =
                  myIntersector.findUnion (meshes.get(i), meshes.get(i+1));
               if (U == null) {
                  throw new IllegalStateException (
                     "CSG union failed for patch solids");
               }
               next.add (U);
            }
            else {
               next.add (meshes.get(i));
            }
         }
         meshes = next;
      }
      return removeDegenerateComponents (meshes.get(0));
   }

   static double DEBUG_CLUSTER_FRAC = 0; // DEBUG
   static double DEBUG_SV_TOL = 1e-6; // DEBUG
   int myNumClusters; // DEBUG
   int myNumClustered; // DEBUG
   int myNumClusterFailed; // DEBUG

   /**
    * Computes the miter displacement for a set of distinct normals.
    */
   static int DEBUG_MITER_QP = 0; // DEBUG

   /**
    * Finds the minimum-norm x satisfying n_k . x >= d for all normals n_k,
    * by enumerating active sets of one to three normals. Returns false if
    * no feasible x is found. DEBUG
    */
   static boolean minNormFeasible (List<Vector3d> nrms, double d, Vector3d x) {
      int n = nrms.size();
      if (n > 16) {
         return false;
      }
      double best = Double.POSITIVE_INFINITY;
      Vector3d y = new Vector3d();
      Matrix3d G = new Matrix3d();
      Vector3d w = new Vector3d();
      for (int i=0; i<n; i++) {
         for (int j=i; j<n; j++) {
            for (int k=j; k<n; k++) {
               // active set {i,j,k}, with repeats meaning a smaller set
               int na = (i==j ? 1 : (j==k ? 2 : 3));
               Vector3d[] a;
               if (na == 1) {
                  if (j != i || k != i) continue;
                  a = new Vector3d[] { nrms.get(i) };
               }
               else if (na == 2) {
                  if (k != j) continue;
                  a = new Vector3d[] { nrms.get(i), nrms.get(j) };
               }
               else {
                  a = new Vector3d[] { nrms.get(i), nrms.get(j), nrms.get(k) };
               }
               // y = A^T (A A^T)^{-1} d 1
               if (na == 1) {
                  y.scale (d, a[0]);
               }
               else if (na == 2) {
                  double g01 = a[0].dot (a[1]);
                  double det = 1 - g01*g01;
                  if (det < 1e-10) continue;
                  double l0 = d*(1-g01)/det;
                  y.scale (l0, a[0]);
                  y.scaledAdd (l0, a[1]);
               }
               else {
                  for (int r=0; r<3; r++) {
                     for (int c=0; c<3; c++) {
                        G.set (r, c, a[r].dot (a[c]));
                     }
                  }
                  if (Math.abs (G.determinant()) < 1e-10) continue;
                  G.invert();
                  w.set (d, d, d);
                  G.mul (w, w);
                  y.setZero();
                  for (int r=0; r<3; r++) {
                     y.scaledAdd (w.get(r), a[r]);
                  }
               }
               double mag = y.norm();
               if (mag >= best) continue;
               boolean feasible = true;
               for (Vector3d m : nrms) {
                  if (m.dot (y) < d*(1-1e-9)) {
                     feasible = false;
                     break;
                  }
               }
               if (feasible) {
                  best = mag;
                  x.set (y);
               }
            }
         }
      }
      return best < Double.POSITIVE_INFINITY;
   }

   /**
    * Adds to x the truncated pseudo-inverse solution of M x = b, for a
    * symmetric positive semi-definite M, dropping singular values below
    * tol times the largest. Falls back to a symmetric eigendecomposition
    * if the SVD fails to converge, which it can for nearly rank-one M.
    */
   static void pinvSolve (
      SVDecomposition3d svd, Matrix3d M, Vector3d b, double tol, Vector3d x) {
      Vector3d sv = new Vector3d();
      Matrix3d U, V;
      try {
         svd.factor (M);
         svd.getS (sv);
         U = svd.getU();
         V = svd.getV();
      }
      catch (NumericalException e) {
         U = new Matrix3d();
         new SymmetricMatrix3d (M).getEigenValues (sv, U);
         V = U;
      }
      double smax = Math.max (sv.x, Math.max (sv.y, sv.z));
      Vector3d col = new Vector3d();
      for (int k=0; k<3; k++) {
         double sk = sv.get(k);
         if (sk > tol*smax) {
            U.getColumn (k, col);
            double c = col.dot (b)/sk;
            V.getColumn (k, col);
            x.scaledAdd (c, col);
         }
      }
   }

   private static class MiterSolver {
      Matrix3d M = new Matrix3d();
      Vector3d b = new Vector3d();
      Vector3d sv = new Vector3d();
      Vector3d col = new Vector3d();
      SVDecomposition3d svd = new SVDecomposition3d();

      /**
       * Sets x to the least-squares solution of n_k . x = d over the
       * normals n_k, scaled up if needed so that n_k . x >= d for all k,
       * and limited in length to MAX_MITER*d. Returns false, with x set to
       * zero, if the normals are too divergent for a single displacement.
       */
      boolean solve (List<Vector3d> nrms, double d, Vector3d x) {
         x.setZero();
         M.setZero();
         b.setZero();
         for (Vector3d n : nrms) {
            M.addOuterProduct (n, n);
            b.scaledAdd (d, n);
         }
         // truncated pseudo-inverse solution, which is the minimum-norm
         // solution when the normals do not span 3D (e.g., along a crease)
         pinvSolve (svd, M, b, DEBUG_SV_TOL, x);
         double minProj = Double.POSITIVE_INFINITY;
         for (Vector3d n : nrms) {
            minProj = Math.min (minProj, n.dot (x));
         }
         if (DEBUG_MITER_QP > 0 &&
             (minProj < 0.5*d || (DEBUG_MITER_QP > 1 && minProj < d))) { // DEBUG
            Vector3d y = new Vector3d();
            if (minNormFeasible (nrms, d, y) && y.norm() <= MAX_MITER*d) {
               x.set (y);
               return true;
            }
         }
         if (minProj < 0.5*d) {
            // normals too divergent for a single displacement
            x.setZero();
            return false;
         }
         if (minProj < d) {
            x.scale (d/minProj);
         }
         double mag = x.norm();
         if (mag > MAX_MITER*d) {
            x.scale (MAX_MITER*d/mag);
         }
         return true;
      }
   }

   /**
    * Groups vertices into clusters of radius r. Clusters are grown from
    * seed vertices, taken in decreasing order of their number of distinct
    * normals, across edges shorter than r, adding only vertices within r of
    * the seed. Returns the cluster index of each vertex, or -1 for vertices
    * in no cluster of two or more vertices.
    */
   private int[] clusterVertices (
      PolygonalMesh U, ArrayList<ArrayList<Vector3d>> vnrms,
      ArrayList<HashSet<Integer>> nbrs, double r) {
      int nv = U.numVertices();
      Integer[] order = new Integer[nv];
      for (int i=0; i<nv; i++) {
         order[i] = i;
      }
      Arrays.sort (
         order, (a,b) -> Integer.compare (vnrms.get(b).size(), vnrms.get(a).size()));
      int[] cluster = new int[nv];
      Arrays.fill (cluster, -1);
      int nc = 0;
      int nclustered = 0;
      ArrayList<Integer> members = new ArrayList<>();
      for (int seed : order) {
         if (cluster[seed] != -1 || vnrms.get(seed).isEmpty()) {
            continue;
         }
         Point3d ps = U.getVertex(seed).getPosition();
         members.clear();
         members.add (seed);
         cluster[seed] = nc;
         for (int k=0; k<members.size(); k++) {
            int i = members.get(k);
            Point3d pi = U.getVertex(i).getPosition();
            for (int j : nbrs.get(i)) {
               if (cluster[j] == -1) {
                  Point3d pj = U.getVertex(j).getPosition();
                  if (pi.distance (pj) < r && ps.distance (pj) < r) {
                     cluster[j] = nc;
                     members.add (j);
                  }
               }
            }
         }
         if (members.size() > 1) {
            nc++;
            nclustered += members.size();
         }
         else {
            cluster[seed] = -2; // visited, but alone
         }
      }
      for (int i=0; i<nv; i++) {
         if (cluster[i] < 0) {
            cluster[i] = -1;
         }
      }
      myNumClusters = nc;
      myNumClustered = nclustered;
      return cluster;
   }

   /**
    * Gives all vertices of each cluster the miter of the union of their
    * distinct normals, so that the small faces within a cluster are
    * translated rigidly and cannot invert. If that miter fails, the
    * vertices keep their own displacements.
    */
   private void applyClusterMiters (
      int[] cluster, ArrayList<ArrayList<Vector3d>> vnrms, double d,
      Vector3d[] disp, boolean[] fixed, MiterSolver miter) {
      int nv = cluster.length;
      int nc = 0;
      for (int i=0; i<nv; i++) {
         nc = Math.max (nc, cluster[i]+1);
      }
      ArrayList<ArrayList<Vector3d>> cnrms = new ArrayList<>(nc);
      for (int c=0; c<nc; c++) {
         cnrms.add (new ArrayList<>());
      }
      for (int i=0; i<nv; i++) {
         if (cluster[i] >= 0) {
            ArrayList<Vector3d> list = cnrms.get(cluster[i]);
            for (Vector3d n : vnrms.get(i)) {
               boolean found = false;
               for (Vector3d m : list) {
                  if (m.dot (n) > 1-1e-9) {
                     found = true;
                     break;
                  }
               }
               if (!found) {
                  list.add (n);
               }
            }
         }
      }
      Vector3d[] cdisp = new Vector3d[nc];
      myNumClusterFailed = 0;
      for (int c=0; c<nc; c++) {
         Vector3d x = new Vector3d();
         if (miter.solve (cnrms.get(c), d, x)) {
            cdisp[c] = x;
         }
         else {
            myNumClusterFailed++;
         }
      }
      for (int i=0; i<nv; i++) {
         if (cluster[i] >= 0) {
            if (cdisp[cluster[i]] != null) {
               disp[i].set (cdisp[cluster[i]]);
               fixed[i] = true;
            }
            else {
               cluster[i] = -1;
            }
         }
      }
   }

   /**
    * Offsets the union U outward along its normals by the clearance d. Each
    * vertex is displaced by the least-squares solution of n_k . x = d over
    * the distinct normals n_k of its adjacent faces (a 3D miter), scaled up
    * if needed so that n_k . x >= d for all k, and limited in length to
    * MAX_MITER*d. Vertices for which this fails (e.g., at the tips of thin
    * fins, whose normals are nearly opposite) are displaced instead by
    * harmonic interpolation of the displacements of their neighbors. Faces
    * that become inverted or cross other faces are handled by backing off,
    * as for {@link #offsetUnion}.
    *
    * @return number of faces whose normals remain inverted
    */
   private int offsetIsotropic (PolygonalMesh U, double d) {
      java.util.Arrays.fill (DEBUG_OFF_TIMES, 0); // DEBUG
      long tq = System.nanoTime(); // DEBUG
      U.triangulate();
      PolygonalMesh U0 = // DEBUG
         (DEBUG_FILL_GUARD > 0 || DEBUG_FILL_TRIM > 0) ? U.copy() : null;
      int nv = U.numVertices();
      int nf = U.numFaces();
      Vector3d[] onrm = new Vector3d[nf];
      ArrayList<ArrayList<Vector3d>> vnrms = new ArrayList<>(nv);
      ArrayList<HashSet<Integer>> nbrs = new ArrayList<>(nv);
      for (int i=0; i<nv; i++) {
         vnrms.add (new ArrayList<>());
         nbrs.add (new HashSet<>());
      }
      for (Face f : U.getFaces()) {
         Vector3d n = new Vector3d();
         f.computeNormal (n);
         onrm[f.getIndex()] = n;
         Vertex3d[] vtx = f.getVertices();
         for (Vertex3d v : vtx) {
            int vi = v.getIndex();
            ArrayList<Vector3d> list = vnrms.get(vi);
            boolean found = false;
            for (Vector3d m : list) {
               if (m.dot (n) > 1-1e-9) {
                  found = true;
                  break;
               }
            }
            if (!found) {
               list.add (n);
            }
            for (Vertex3d w : vtx) {
               if (w != v) {
                  nbrs.get(vi).add (w.getIndex());
               }
            }
         }
      }
      // per-vertex displacements
      Vector3d[] disp = new Vector3d[nv];
      boolean[] fixed = new boolean[nv];
      int[] cluster = null; // DEBUG
      if (DEBUG_NRM_MODE == 0) { // DEBUG
      MiterSolver miter = new MiterSolver();
      for (int i=0; i<nv; i++) {
         disp[i] = new Vector3d();
         ArrayList<Vector3d> list = vnrms.get(i);
         if (!list.isEmpty()) {
            fixed[i] = miter.solve (list, d, disp[i]);
         }
      }
      if (DEBUG_CLUSTER_FRAC > 0) { // DEBUG
         cluster = clusterVertices (U, vnrms, nbrs, DEBUG_CLUSTER_FRAC*d);
         applyClusterMiters (cluster, vnrms, d, disp, fixed, miter);
      }
      } // DEBUG
      else {
         computeWeightedDisplacements (U, d, disp, fixed);
      }
      DEBUG_OFF_TIMES[0] = 1e-9*(System.nanoTime()-tq); tq = System.nanoTime(); // DEBUG
      // Harmonic interpolation for the unresolved vertices. Vertices
      // interior to planar regions (one distinct normal) are also included:
      // their offset fixes only the normal component of the displacement,
      // so the tangential component is interpolated from their neighbors,
      // with the displacement projected back onto the offset plane. This
      // lets them follow nearby crease vertices, which would otherwise
      // invert slivers lying next to a crease.
      Vector3d[] planeNrm = new Vector3d[nv];
      int[][] nbrIdxs = new int[nv][];
      int nfree = 0;
      int nplanar = 0;
      for (int i=0; i<nv; i++) {
         if (fixed[i] && vnrms.get(i).size() == 1 &&
             (cluster == null || cluster[i] < 0)) {
            planeNrm[i] = vnrms.get(i).get(0);
         }
         if ((!fixed[i] || planeNrm[i] != null) && !nbrs.get(i).isEmpty()) {
            nbrIdxs[i] = new int[nbrs.get(i).size()];
            int k = 0;
            for (int j : nbrs.get(i)) {
               nbrIdxs[i][k++] = j;
            }
            if (planeNrm[i] != null) {
               nplanar++;
            }
            else {
               nfree++;
            }
         }
      }
      myNumUnresolved = nfree;
      for (int iter=0; nfree+nplanar>0 && iter<HARMONIC_MAX_ITERS; iter++) {
         double maxc = 0;
         for (int i=0; i<nv; i++) {
            int[] nb = nbrIdxs[i];
            if (nb == null) {
               continue;
            }
            double sx = 0, sy = 0, sz = 0;
            for (int j : nb) {
               sx += disp[j].x;
               sy += disp[j].y;
               sz += disp[j].z;
            }
            sx /= nb.length;
            sy /= nb.length;
            sz /= nb.length;
            Vector3d pn = planeNrm[i];
            if (pn != null) {
               // project the average onto the offset plane
               double s = pn.x*sx + pn.y*sy + pn.z*sz - d;
               sx -= s*pn.x;
               sy -= s*pn.y;
               sz -= s*pn.z;
            }
            Vector3d x = disp[i];
            double cx = HARMONIC_SOR*(sx - x.x);
            double cy = HARMONIC_SOR*(sy - x.y);
            double cz = HARMONIC_SOR*(sz - x.z);
            maxc = Math.max (maxc, Math.abs(cx)+Math.abs(cy)+Math.abs(cz));
            x.x += cx;
            x.y += cy;
            x.z += cz;
         }
         if (maxc < HARMONIC_TOL*d) {
            break;
         }
      }
      DEBUG_OFF_TIMES[1] = 1e-9*(System.nanoTime()-tq); tq = System.nanoTime(); // DEBUG
      // apply the displacements, backing off wherever faces are inverted
      Point3d[] p0 = new Point3d[nv];
      for (Vertex3d v : U.getVertices()) {
         p0[v.getIndex()] = new Point3d (v.getPosition());
      }
      double[] scale = new double[nv];
      Arrays.fill (scale, 1.0);
      int ninv = 0;
      int nselfix = 0;
      Vector3d n = new Vector3d();
      for (int iter=0; iter<MAX_BACKOFF_ITERS; iter++) {
         for (Vertex3d v : U.getVertices()) {
            int vi = v.getIndex();
            v.getPosition().scaledAdd (scale[vi], disp[vi], p0[vi]);
         }
         U.notifyVertexPositionsModified();
         HashSet<Integer> backoff = new HashSet<>();
         ninv = 0;
         for (Face f : U.getFaces()) {
            f.computeNormal (n);
            if (n.dot (onrm[f.getIndex()]) < BACKOFF_COS) {
               ninv++;
               for (Vertex3d v : f.getVertices()) {
                  backoff.add (v.getIndex());
                  backoff.addAll (nbrs.get(v.getIndex()));
               }
            }
         }
         DEBUG_OFF_TIMES[2] += 1e-9*(System.nanoTime()-tq); tq = System.nanoTime(); // DEBUG
         DEBUG_OFF_TIMES[4] = iter+1; // DEBUG
         if (iter == 0) {
            myNumInitialInverted = ninv;
         }
         // The self-intersection test is much more expensive than the
         // inversion test, and backing off inverted faces often removes
         // self-intersections as well, so it is done only once there are
         // no inverted faces.
         if (ninv == 0 || DEBUG_NO_BACKOFF) { // DEBUG
            nselfix = addSelfIntersectingVertices (U, backoff, nbrs);
            DEBUG_OFF_TIMES[3] += 1e-9*(System.nanoTime()-tq); tq = System.nanoTime(); // DEBUG
            if (nselfix == 0 || DEBUG_NO_BACKOFF) { // DEBUG
               break;
            }
         }
         else {
            nselfix = -1; // not computed
         }
         for (int vi : backoff) {
            scale[vi] = (scale[vi] < 1e-3 ? 0 : 0.5*scale[vi]);
         }
      }
      myNumBackedOff = 0;
      myMaxShortfall = 0;
      for (int i=0; i<nv; i++) {
         if (scale[i] < 1) {
            myNumBackedOff++;
            myMaxShortfall = Math.max (
               myMaxShortfall, (1-scale[i])*disp[i].norm());
         }
      }
      if (nselfix < 0) {
         // iteration limit reached with faces still inverted
         nselfix = findSelfIntersections (U).size();
      }
      myNumSelfIntersections = nselfix;
      if (DEBUG_NO_BACKOFF && DEBUG_DELETE_FILL > 0) { // DEBUG
         HashMap<Face,Vector3d> fnrms = new HashMap<>();
         for (Face f : U.getFaces()) {
            fnrms.put (f, onrm[f.getIndex()]);
         }
         int[] res = deleteAndFill (U, fnrms, DEBUG_DELETE_FILL, U0, d);
         ninv = res[0];
         myNumSelfIntersections = res[1];
      }
      return ninv;
   }

   static int DEBUG_DELETE_FILL = 0; // DEBUG
   static java.util.function.BiFunction<PolygonalMesh,PolygonalMesh,PolygonalMesh>
      DEBUG_POSTOFF_FUNC = null; // DEBUG
   static int DEBUG_FILL_GROW = 0; // DEBUG
   int myNumOpenAfterFill; // DEBUG
   HashSet<Integer> myDebugPatchFaces = new HashSet<>(); // DEBUG
   static boolean DEBUG_FILL_DP = false; // DEBUG
   static int DEBUG_FILL_GROW_MAX = 100; // DEBUG
   static double DEBUG_FILL_GUARD = 0; // DEBUG
   static double DEBUG_FILL_TRIM = 0; // DEBUG
   double myFrameTopA = Double.POSITIVE_INFINITY; // DEBUG: top of A in F
   static boolean DEBUG_GUARD_FINAL = Boolean.getBoolean ("guardFinal"); // DEBUG
   static double DEBUG_GUARD_ZOFF = Double.parseDouble (System.getProperty ("guardZoff", "1")); // DEBUG

   /**
    * DEBUG: refines the fill patch given by faces, splitting interior patch
    * edges longer than h at their midpoints, and then moves the new
    * vertices so that they are at least d outside U0, alternating with
    * Laplacian smoothing. Faces lying wholly above zmax, which do not
    * affect R, are left alone.
    */
   static void guardPatch (
      PolygonalMesh U, ArrayList<Face> faces, PolygonalMesh U0,
      double d, double h, double zmax) {
      LinkedHashSet<Face> patch = new LinkedHashSet<>();
      for (Face f : faces) {
         for (Vertex3d v : f.getVertices()) {
            if (v.getPosition().z <= zmax) {
               patch.add (f);
               break;
            }
         }
      }
      ArrayList<Vertex3d> added = new ArrayList<>(); // interior: smoothed
      int nsplit = 0;
      int maxSplits = 50*faces.size();
      HashSet<Vertex3d> stuck = new HashSet<>(); // ends of unsplittable edges
      while (nsplit < maxSplits) {
         HalfEdge longest = null;
         double maxLen = h;
         for (Face f : patch) {
            // consider only the longest edge of each face, so that faces
            // whose longest edge is open are left alone
            HalfEdge he = f.firstHalfEdge();
            HalfEdge fmax = null;
            double flen = 0;
            do {
               double len = he.length();
               if (len > flen) {
                  flen = len;
                  fmax = he;
               }
               he = he.getNext();
            } while (he != f.firstHalfEdge());
            if (flen > maxLen && fmax.opposite != null &&
                !(stuck.contains (fmax.head) && stuck.contains (fmax.tail))) {
               maxLen = flen;
               longest = fmax;
            }
         }
         if (longest == null) {
            break;
         }
         HalfEdge he = longest;
         Vertex3d a = he.tail, b = he.head;
         Vertex3d c = he.getNext().head;
         Vertex3d e = he.opposite.getNext().head;
         Face f = he.getFace(), g = he.opposite.getFace();
         boolean gInPatch = patch.contains (g);
         Point3d pm = new Point3d();
         pm.combine (0.5, a.getPosition(), 0.5, b.getPosition());
         patch.remove (f);
         patch.remove (g);
         U.removeFace (f);
         U.removeFace (g);
         Vertex3d m = U.addVertex (pm);
         patch.add (U.addFace (a, m, c));
         patch.add (U.addFace (m, b, c));
         Face g0 = U.addFace (b, m, e);
         Face g1 = U.addFace (m, a, e);
         if (b.findIncidentHalfEdge (a) != null ||
             a.findIncidentHalfEdge (b) != null) {
            // edge still present (non-manifold): don't split it again
            stuck.add (a);
            stuck.add (b);
         }
         if (gInPatch) {
            patch.add (g0);
            patch.add (g1);
            added.add (m);
         }
         nsplit++;
      }
      if (added.size() == 0) {
         return;
      }
      BVFeatureQuery q = new BVFeatureQuery();
      Point3d near = new Point3d();
      Vector3d nrm = new Vector3d();
      Vector3d dir = new Vector3d();
      int npushed = 0;
      HashMap<Vertex3d,Point3d> pos0 = new HashMap<>();
      for (Vertex3d v : added) {
         pos0.put (v, new Point3d (v.getPosition()));
      }
      for (int iter=0; iter<5; iter++) {
         // Laplacian smoothing of new vertices
         Point3d[] newp = new Point3d[added.size()];
         for (int k=0; k<added.size(); k++) {
            Vertex3d v = added.get(k);
            Point3d avg = new Point3d();
            int cnt = 0;
            Iterator<HalfEdge> it = v.getIncidentHalfEdges();
            while (it.hasNext()) {
               avg.add (it.next().tail.getPosition());
               cnt++;
            }
            newp[k] = avg;
            newp[k].scale (1.0/cnt);
         }
         for (int k=0; k<added.size(); k++) {
            added.get(k).setPosition (newp[k]);
         }
         // push outside U0 by at least d
         npushed = 0;
         for (Vertex3d v : added) {
            Point3d p = v.getPosition();
            Face nf = q.nearestFaceToPoint (near, null, U0, p);
            nf.computeNormal (nrm);
            dir.sub (p, near);
            double dist = dir.norm();
            boolean outside = dir.dot (nrm) > 0;
            if (!outside || dist < d) {
               if (outside && dist > 1e-12*d) {
                  dir.scale (1/dist);
               }
               else {
                  dir.set (nrm);
               }
               p.scaledAdd (d, dir, near);
               v.setPosition (p);
               npushed++;
            }
         }
      }
      U.notifyVertexPositionsModified();
      // revert the moved vertices of faces that now cross other faces,
      // so that the guard never adds self-intersections
      int nreverted = 0;
      for (int iter=0; iter<5; iter++) {
         HashSet<Vertex3d> revert = new HashSet<>();
         for (Face[] pair : findSelfIntersections (U)) {
            for (Face f : pair) {
               for (Vertex3d v : f.getVertices()) {
                  if (pos0.containsKey (v) &&
                      !v.getPosition().equals (pos0.get (v))) {
                     revert.add (v);
                  }
               }
            }
         }
         if (revert.isEmpty()) {
            break;
         }
         for (Vertex3d v : revert) {
            v.setPosition (pos0.get (v));
         }
         nreverted += revert.size();
         U.notifyVertexPositionsModified();
      }
      System.out.printf (
         "  guardPatch: faces %d split %d interior %d pushed %d reverted %d%n",
         faces.size(), nsplit, added.size(), npushed, nreverted);
   }

   private static boolean hasRimEdge (Face f, HashSet<HalfEdge> rimEdges) {
      HalfEdge he = f.firstHalfEdge();
      do {
         if (rimEdges.contains (he)) {
            return true;
         }
         he = he.getNext();
      } while (he != f.firstHalfEdge());
      return false;
   }

   /**
    * DEBUG: fills each boundary loop of mesh with at most maxSize edges,
    * using the dynamic-programming triangulation of Liepa (2003): minimize
    * the maximum dihedral angle, then the area. Diagonals that are already
    * mesh edges are not used. Returns the number of loops filled.
    */
   static int fillHolesDP (
      PolygonalMesh mesh, int maxSize, HashSet<HalfEdge> rimEdges) {
      int nfilled = 0;
      int nfailed = 0;
      // DP only, with no size limit or planar fallback
      MeshHoleFiller filler = new MeshHoleFiller();
      filler.setMaxDPSize (Integer.MAX_VALUE);
      filler.setPlanarFallback (false);
      filler.setMinAltitudeRatio (1e-8);
      for (ArrayList<HalfEdge> loop :
              MeshHoleFiller.findBoundaryLoops (mesh)) {
         int n = loop.size();
         if (n < 3 || (rimEdges == null && maxSize > 0 && n > maxSize)) {
            continue;
         }
         int r0 = -1; // index of a rim edge in the loop
         if (rimEdges != null) {
            for (int i=0; i<n; i++) {
               if (rimEdges.contains (loop.get(i))) {
                  r0 = i;
                  break;
               }
            }
         }
         if (r0 == -1) {
            if (filler.fillLoop (mesh, loop, /*closed=*/true)) {
               nfilled++;
            }
            else {
               nfailed++;
            }
            continue;
         }
         // loop includes the rim: fill each run of non-rim edges, closing
         // it with a chord between its end vertices that becomes new rim.
         // If the chord is already a mesh edge, extend the run over
         // following edges and retry.
         boolean[] isRim = new boolean[n];
         for (int i=0; i<n; i++) {
            isRim[i] = rimEdges.contains (loop.get(i));
         }
         boolean[] done = new boolean[n];
         for (int k=1; k<=n; k++) {
            int i0 = (r0+k)%n;
            if (isRim[i0] || done[i0]) {
               continue;
            }
            int len = 0;
            while (len < n && !isRim[(i0+len)%n]) {
               len++;
            }
            boolean ok = false;
            for (int ext=0; ext<=4 && !ok && len+ext < n; ext++) {
               ArrayList<HalfEdge> rn = new ArrayList<>();
               for (int j=0; j<len+ext; j++) {
                  rn.add (loop.get ((i0+j)%n));
               }
               Vertex3d va = rn.get(0).tail;
               Vertex3d vb = rn.get(rn.size()-1).head;
               if (va == vb) {
                  ok = rn.size() >= 3 && filler.fillLoop (mesh, rn, true);
               }
               else {
                  ok = filler.fillLoop (mesh, rn, false);
                  if (ok) {
                     HalfEdge chord = vb.findIncidentHalfEdge (va);
                     if (chord != null) {
                        rimEdges.add (chord);
                     }
                  }
               }
               if (ok) {
                  for (int j=0; j<len+ext; j++) {
                     done[(i0+j)%n] = true;
                  }
               }
            }
            if (ok) {
               nfilled++;
            }
            else {
               nfailed++;
               for (int j=0; j<len; j++) {
                  done[(i0+j)%n] = true;
               }
            }
         }
      }
      if (nfailed > 0) {
         System.out.printf ("  fillHolesDP: %d loops failed%n", nfailed);
      }
      return nfilled;
   }

   /**
    * DEBUG: removes faces of U that are inverted with respect to their
    * original normals (given by fnrms), or that cross other faces, and fills
    * the resulting holes, repeating for up to npasses passes. Holes are
    * filled only if they have fewer edges than the open rim of U, so that
    * the rim is left open.
    *
    * @return number of inverted faces and self-intersecting pairs left
    */
   private int[] deleteAndFill (
      PolygonalMesh U, HashMap<Face,Vector3d> fnrms, int npasses,
      PolygonalMesh U0, double d) {
      int nrim = 0;
      HashSet<Vertex3d> rimVerts = new HashSet<>();
      HashSet<HalfEdge> rimEdges = new HashSet<>();
      HashSet<Face> rimFaces = new HashSet<>();
      for (Face f : U.getFaces()) {
         HalfEdge he = f.firstHalfEdge();
         do {
            if (he.opposite == null) {
               nrim++;
               rimVerts.add (he.head);
               rimVerts.add (he.tail);
               rimEdges.add (he);
               rimFaces.add (f);
            }
            he = he.getNext();
         } while (he != f.firstHalfEdge());
      }
      Vector3d n = new Vector3d();
      int ninv = 0;
      int nselfix = 0;
      HashSet<Face> patchAll = new HashSet<>();
      boolean guarded = false;
      while (true) {
      for (int pass=0; pass<npasses; pass++) {
         LinkedHashSet<Face> bad = new LinkedHashSet<>();
         ninv = 0;
         for (Face f : U.getFaces()) {
            Vector3d n0 = fnrms.get (f);
            if (n0 != null) {
               f.computeNormal (n);
               if (n.dot (n0) < BACKOFF_COS) {
                  bad.add (f);
                  ninv++;
               }
            }
         }
         ArrayList<Face[]> pairs = findSelfIntersections (U);
         nselfix = pairs.size();
         for (Face[] pair : pairs) {
            bad.add (pair[0]);
            bad.add (pair[1]);
         }
         int ntrim = 0;
         if (DEBUG_FILL_DP && DEBUG_FILL_TRIM > 0 && U0 != null && !guarded) {
            // delete faces around vertices that lie closer than
            // DEBUG_FILL_TRIM*d to the original surface
            BVFeatureQuery q = new BVFeatureQuery();
            Point3d near = new Point3d();
            for (Vertex3d v : U.getVertices()) {
               if (rimVerts.contains (v)) {
                  continue;
               }
               q.nearestFaceToPoint (near, null, U0, v.getPosition());
               if (near.distance (v.getPosition()) < DEBUG_FILL_TRIM*d) {
                  ntrim++;
                  Iterator<HalfEdge> it = v.getIncidentHalfEdges();
                  while (it.hasNext()) {
                     bad.add (it.next().getFace());
                  }
               }
            }
         }
         if (DEBUG_FILL_DP) {
            PolygonalMeshCheck chk = new PolygonalMeshCheck();
            chk.check (U, false);
            for (Vertex3d v : chk.getNonManifoldVertices()) {
               if (!rimVerts.contains (v)) {
                  Iterator<HalfEdge> it = v.getIncidentHalfEdges();
                  while (it.hasNext()) {
                     bad.add (it.next().getFace());
                  }
               }
            }
         }
         if (bad.size() == 0) {
            break;
         }
         int ngrow = DEBUG_FILL_GROW +
            (DEBUG_FILL_DP ? Math.min (pass, DEBUG_FILL_GROW_MAX) : 0);
         for (int g=0; g<ngrow; g++) {
            ArrayList<Face> add = new ArrayList<>();
            for (Face f : bad) {
               for (Vertex3d v : f.getVertices()) {
                  Iterator<HalfEdge> it = v.getIncidentHalfEdges();
                  while (it.hasNext()) {
                     Face g1 = it.next().getFace();
                     if (!DEBUG_FILL_DP || !hasRimEdge (g1, rimEdges)) {
                        add.add (g1);
                     }
                  }
               }
            }
            bad.addAll (add);
         }
         U.removeFaces (new ArrayList<>(bad));
         U.removeDisconnectedVertices();
         int nf0 = U.numFaces();
         if (DEBUG_FILL_DP) {
            fillHolesDP (U, nrim-1, rimEdges);
            if (U0 != null && DEBUG_FILL_GUARD > 0 && !DEBUG_GUARD_FINAL) {
               ArrayList<Face> patch = new ArrayList<>();
               for (int fi=nf0; fi<U.numFaces(); fi++) {
                  patch.add (U.getFace (fi));
               }
               guardPatch (U, patch, U0, d, DEBUG_FILL_GUARD*d, myFrameTopA+DEBUG_GUARD_ZOFF*d);
            }
         }
         else {
            maspack.geometry.MeshUtilities.closeHoles (U, nrim-1);
         }
         for (int fi=nf0; fi<U.numFaces(); fi++) {
            patchAll.add (U.getFace (fi));
         }
         int nopen = 0;
         for (Face f : U.getFaces()) {
            HalfEdge he = f.firstHalfEdge();
            do {
               if (he.opposite == null) {
                  nopen++;
               }
               he = he.getNext();
            } while (he != f.firstHalfEdge());
         }
         myNumOpenAfterFill = nopen;
         System.out.printf (
            "  fill pass %d: trim %d inv %d selfix %d removed %d added %d open %d (rim %d) manifold %b%n",
            pass, ntrim, ninv, nselfix, bad.size(), U.numFaces()-nf0, nopen, nrim,
            U.isManifold());
      }
      if (guarded || !DEBUG_FILL_DP || U0 == null || DEBUG_FILL_GUARD <= 0 ||
          !DEBUG_GUARD_FINAL) {
         break;
      }
      {
         // one guard pass over the converged patches
         ArrayList<Face> patch = new ArrayList<>();
         HashSet<Face> before = new HashSet<>(U.getFaces());
         for (Face f : U.getFaces()) {
            if (patchAll.contains (f)) {
               patch.add (f);
            }
         }
         guardPatch (
            U, patch, U0, d, DEBUG_FILL_GUARD*d,
            myFrameTopA+DEBUG_GUARD_ZOFF*d);
         for (Face f : U.getFaces()) {
            if (!before.contains (f)) {
               patchAll.add (f);
            }
         }
      }
      guarded = true;
      // the refinement can expose crossings (e.g., at zero-thickness
      // fins); if so, repeat the fill passes, without the guard
      if (findSelfIntersections (U).size() == 0) {
         break;
      }
      }
      // final count
      ninv = 0;
      for (Face f : U.getFaces()) {
         Vector3d n0 = fnrms.get (f);
         if (n0 != null) {
            f.computeNormal (n);
            if (n.dot (n0) < BACKOFF_COS) {
               ninv++;
            }
         }
      }
      nselfix = findSelfIntersections (U).size();
      System.out.printf ("  fill final: inv %d selfix %d%n", ninv, nselfix);
      myDebugPatchFaces.clear();
      for (Face f : U.getFaces()) {
         if (patchAll.contains (f)) {
            myDebugPatchFaces.add (f.getIndex());
         }
      }
      PolygonalMeshCheck chk = new PolygonalMeshCheck();
      chk.check (U, false);
      System.out.printf (
         "  fill final: nmedges %d nmverts %d zfaces %d%n",
         chk.getNonManifoldEdges().size(), chk.getNonManifoldVertices().size(),
         chk.getZeroAreaFaces().size());
      return new int[] { ninv, nselfix };
   }

   /**
    * Queries whether segment ab crosses the interior of triangle t,
    * passing strictly from one side of its plane to the other.
    */
   private static boolean segmentCrossesTriangle (
      Point3d a, Point3d b, Point3d[] t) {
      Vector3d e1 = new Vector3d();
      Vector3d e2 = new Vector3d();
      Vector3d nrm = new Vector3d();
      e1.sub (t[1], t[0]);
      e2.sub (t[2], t[0]);
      nrm.cross (e1, e2);
      Vector3d del = new Vector3d();
      del.sub (a, t[0]);
      double sa = nrm.dot (del);
      del.sub (b, t[0]);
      double sb = nrm.dot (del);
      if ((sa >= 0 && sb >= 0) || (sa <= 0 && sb <= 0)) {
         return false;
      }
      double s = sa/(sa-sb);
      Point3d p = new Point3d();
      p.combine (1-s, a, s, b);
      Vector3d c = new Vector3d();
      for (int k=0; k<3; k++) {
         e1.sub (t[(k+1)%3], t[k]);
         del.sub (p, t[k]);
         c.cross (e1, del);
         if (c.dot (nrm) <= 0) {
            return false;
         }
      }
      return true;
   }

   /**
    * Queries whether two triangular faces cross each other, i.e., whether
    * an edge of either crosses the interior of the other. Coplanar faces
    * are not considered to cross.
    */
   private static boolean trianglesCross (Face f0, Face f1) {
      Point3d[] t0 = new Point3d[3];
      Point3d[] t1 = new Point3d[3];
      for (int k=0; k<3; k++) {
         t0[k] = f0.getVertex(k).getPosition();
         t1[k] = f1.getVertex(k).getPosition();
      }
      for (int k=0; k<3; k++) {
         if (segmentCrossesTriangle (t0[k], t0[(k+1)%3], t1) ||
             segmentCrossesTriangle (t1[k], t1[(k+1)%3], t0)) {
            return true;
         }
      }
      return false;
   }

   /**
    * Finds the pairs of non-adjacent faces of a triangular mesh that cross
    * each other (see {@link #trianglesCross}).
    *
    * @param mesh triangular mesh
    * @return list of crossing face pairs
    */
   static ArrayList<Face[]> findSelfIntersections (PolygonalMesh mesh) {
      ArrayList<TriTriIntersection> isects = new ArrayList<>();
      new BVIntersector().intersectMeshMesh (isects, mesh, mesh);
      ArrayList<Face[]> pairs = new ArrayList<>();
      for (TriTriIntersection isect : isects) {
         Face f0 = isect.face0;
         Face f1 = isect.face1;
         if (f0.getIndex() >= f1.getIndex()) {
            continue; // each pair is reported twice
         }
         boolean adjacent = false;
         for (Vertex3d a : f0.getVertices()) {
            for (Vertex3d b : f1.getVertices()) {
               if (a == b) {
                  adjacent = true;
               }
            }
         }
         // BVIntersector is used only to find candidate pairs, since it can
         // report spurious intersections between (nearly) parallel faces.
         if (!adjacent && trianglesCross (f0, f1)) {
            pairs.add (new Face[] { f0, f1 });
         }
      }
      return pairs;
   }

   /**
    * Finds pairs of non-adjacent faces of the triangular mesh U that cross
    * each other, and adds their vertices, and those vertices' neighbors, to
    * the set of vertices to be backed off. Overlaps within a plane are not
    * detected, but would also invert faces, which is detected separately.
    *
    * @return number of crossing face pairs
    */
   private static int addSelfIntersectingVertices (
      PolygonalMesh U, HashSet<Integer> backoff,
      ArrayList<HashSet<Integer>> nbrs) {
      ArrayList<Face[]> pairs = findSelfIntersections (U);
      for (Face[] pair : pairs) {
         for (Face f : pair) {
            for (Vertex3d v : f.getVertices()) {
               backoff.add (v.getIndex());
               backoff.addAll (nbrs.get(v.getIndex()));
            }
         }
      }
      return pairs.size();
   }

   private static double[] bounds2d (double[][] t) {
      double[] b = new double[] {
         Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
         Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
      for (double[] p : t) {
         b[0] = Math.min (b[0], p[0]);
         b[1] = Math.min (b[1], p[1]);
         b[2] = Math.max (b[2], p[0]);
         b[3] = Math.max (b[3], p[1]);
      }
      return b;
   }

   /**
    * Uniform grid of triangles in the xy plane, for finding the triangles
    * whose xy bounds overlap a given box.
    */
   private static class TriangleGrid2d {
      ArrayList<double[][]> tris;
      double[][] bnds;
      double x0, y0, h;
      int nx, ny;
      int[][] cells;
      int[] stamps;
      int stamp = 0;
      ArrayList<Integer> found = new ArrayList<>();

      TriangleGrid2d (ArrayList<double[][]> tris) {
         this.tris = tris;
         int n = tris.size();
         bnds = new double[n][];
         double xlo = Double.POSITIVE_INFINITY, ylo = Double.POSITIVE_INFINITY;
         double xhi = Double.NEGATIVE_INFINITY, yhi = Double.NEGATIVE_INFINITY;
         double hsum = 0;
         for (int k=0; k<n; k++) {
            double[] b = bounds2d (tris.get(k));
            bnds[k] = b;
            xlo = Math.min (xlo, b[0]); ylo = Math.min (ylo, b[1]);
            xhi = Math.max (xhi, b[2]); yhi = Math.max (yhi, b[3]);
            hsum += Math.max (b[2]-b[0], b[3]-b[1]);
         }
         x0 = xlo;
         y0 = ylo;
         // cell size: the mean triangle extent, limited so that the number
         // of cells is at most a few times the number of triangles
         h = Math.max (hsum/Math.max(n,1), 1e-12);
         double area = Math.max (xhi-xlo, h)*Math.max (yhi-ylo, h);
         h = Math.max (h, Math.sqrt (area/(4.0*Math.max(n,1))));
         nx = (int)((xhi-xlo)/h) + 1;
         ny = (int)((yhi-ylo)/h) + 1;
         int[] counts = new int[nx*ny];
         for (double[] b : bnds) {
            for (int i=cx(b[0]); i<=cx(b[2]); i++) {
               for (int j=cy(b[1]); j<=cy(b[3]); j++) {
                  counts[i*ny+j]++;
               }
            }
         }
         cells = new int[nx*ny][];
         for (int c=0; c<cells.length; c++) {
            cells[c] = new int[counts[c]];
            counts[c] = 0;
         }
         for (int k=0; k<n; k++) {
            double[] b = bnds[k];
            for (int i=cx(b[0]); i<=cx(b[2]); i++) {
               for (int j=cy(b[1]); j<=cy(b[3]); j++) {
                  int c = i*ny+j;
                  cells[c][counts[c]++] = k;
               }
            }
         }
         stamps = new int[n];
      }

      int cx (double x) {
         return Math.max (0, Math.min (nx-1, (int)Math.floor ((x-x0)/h)));
      }

      int cy (double y) {
         return Math.max (0, Math.min (ny-1, (int)Math.floor ((y-y0)/h)));
      }

      /**
       * Returns the indices of the triangles whose bounds overlap the box
       * tb = (xmin, ymin, xmax, ymax). The returned list is reused.
       */
      ArrayList<Integer> findOverlapping (double[] tb) {
         found.clear();
         stamp++;
         for (int i=cx(tb[0]); i<=cx(tb[2]); i++) {
            for (int j=cy(tb[1]); j<=cy(tb[3]); j++) {
               for (int k : cells[i*ny+j]) {
                  if (stamps[k] == stamp) {
                     continue;
                  }
                  stamps[k] = stamp;
                  double[] b = bnds[k];
                  if (b[0] <= tb[2] && b[2] >= tb[0] &&
                      b[1] <= tb[3] && b[3] >= tb[1]) {
                     found.add (k);
                  }
               }
            }
         }
         return found;
      }
   }

   /**
    * Computes a level along u that lies safely below both meshes A and B, for
    * use as the bottom of the patch solids.
    */
   protected double computeBottomLevel (
      PolygonalMesh meshA, PolygonalMesh meshB, Vector3d u) {

      double[] rangeA = computeRange (meshA, u);
      double[] rangeB = computeRange (meshB, u);
      double min = Math.min (rangeA[0], rangeB[0]);
      double max = Math.max (rangeA[1], rangeB[1]);
      double margin = 0.05*(max-min) + MAX_MITER*myClearance;
      return min - margin;
   }

   private double[] computeRange (PolygonalMesh mesh, Vector3d u) {
      double min = Double.POSITIVE_INFINITY;
      double max = Double.NEGATIVE_INFINITY;
      Point3d pw = new Point3d();
      for (Vertex3d v : mesh.getVertices()) {
         v.getWorldPoint (pw);
         double s = pw.dot (u);
         min = Math.min (min, s);
         max = Math.max (max, s);
      }
      return new double[] { min, max };
   }

   /**
    * Creates the set of closed patch solids whose union forms the volume
    * swept out by mesh B as it moves along u, truncated at the plane
    * {@code p.u = ulow}. All solids are in world coordinates.
    *
    * @param meshB mesh describing the inserted part, at its final location
    * @param u direction along which B moves when it is inserted
    * @param ulow level along u at which the solids are truncated. Should
    * be below B.
    * @return list of patch solids
    */
   public ArrayList<PolygonalMesh> createSweptSolids (
      PolygonalMesh meshB, Vector3d u, double ulow) {

      Vector3d dir = new Vector3d (u);
      dir.normalize();
      RotationMatrix3d R = new RotationMatrix3d();
      R.setZDirection (dir);

      initialize (meshB, R);
      ulow = setBottomLevel (ulow);
      myNumSplits = 0;
      myNumFailedPatches = 0;
      myNumNotchFills = 0;

      ArrayList<Integer> leading = new ArrayList<>();
      for (int fi=0; fi<myLeading.length; fi++) {
         if (myLeading[fi]) {
            leading.add (fi);
         }
      }
      ArrayList<ArrayList<Integer>> patches = new ArrayList<>();
      ArrayList<TopSurface> tops = new ArrayList<>();
      for (ArrayList<Integer> patch : findConnectedPatches (leading)) {
         processPatch (patch, patches, tops);
      }
      boolean[] redundant = findRedundantTops (tops);
      myNumRedundant = 0;
      ArrayList<PolygonalMesh> solids = new ArrayList<>();
      for (int k=0; k<tops.size(); k++) {
         if (redundant[k]) {
            myNumRedundant++;
         }
         else {
            solids.add (tops.get(k).createSolid (ulow, R));
         }
      }
      if (myVerbose) {
         System.out.println (
            "RecessBuilder: " + solids.size() + " patch solids, " +
            myNumSplits + " splits, " + myNumFailedPatches + " failures, " +
            myNumRedundant + " redundant");
      }
      myMeshB = null;
      myFaceIdxs = null;
      return solids;
   }

   /**
    * Finds top surfaces whose solids are contained in the solid of another
    * (non-redundant) top surface. All solids extend down to the same
    * level, and each top projects one-to-one onto the xy plane, so the
    * solid of top k is contained in that of top j if the projection of k
    * lies within that of j, and j is on or above k everywhere there. Such
    * solids contribute nothing to the recess, but their faces can leave
    * small, irregular facets in the result. Larger tops are checked as
    * containers first.
    *
    * @param tops top surfaces
    * @return flags indicating which tops are redundant
    */
   private boolean[] findRedundantTops (ArrayList<TopSurface> tops) {
      int n = tops.size();
      boolean[] redundant = new boolean[n];
      if (n < 2) {
         return redundant;
      }
      double ztol = 1e-10*myLength;
      double[][] bounds = new double[n][];
      double[] areas = new double[n];
      TriangleLocator[] locators = new TriangleLocator[n];
      for (int k=0; k<n; k++) {
         TopSurface top = tops.get(k);
         double[] b = new double[] {
            Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
         for (Point3d p : top.pnts) {
            b[0] = Math.min (b[0], p.x); b[1] = Math.min (b[1], p.y);
            b[2] = Math.max (b[2], p.x); b[3] = Math.max (b[3], p.y);
         }
         bounds[k] = b;
         for (int[] tri : top.tris) {
            areas[k] += area2d (
               top.pnts.get(tri[0]), top.pnts.get(tri[1]), top.pnts.get(tri[2]));
         }
      }
      // try larger tops first, both as containers and as candidates
      Integer[] order = new Integer[n];
      for (int k=0; k<n; k++) {
         order[k] = k;
      }
      Arrays.sort (order, (a, b) -> Double.compare (areas[b], areas[a]));
      for (int k : order) {
         double[] bk = bounds[k];
         for (int j : order) {
            if (j == k || redundant[j] || areas[j] < areas[k]) {
               continue;
            }
            double[] bj = bounds[j];
            if (bk[0] < bj[0] || bk[1] < bj[1] ||
                bk[2] > bj[2] || bk[3] > bj[3]) {
               continue;
            }
            TopSurface tj = tops.get(j);
            if (locators[j] == null) {
               locators[j] = new TriangleLocator (
                  tj.pnts, tj.tris, meanEdgeLength (tj.pnts, tj.tris));
            }
            double d = containmentDeficit (tj, locators[j], tops.get(k));
            if (d <= ztol) {
               redundant[k] = true;
               break;
            }
         }
      }
      return redundant;
   }

   /**
    * Determines how far top surface {@code tk} rises above top surface
    * {@code tj}, provided that the projection of tk lies within that of tj;
    * see {@link #findRedundantTops}. Each triangle of tk is clipped against
    * the triangles of tj, and the height difference is evaluated at the
    * vertices of each clipped piece, which suffices since both surfaces are
    * linear on each piece.
    *
    * @return the largest amount by which tk lies above tj (0 or less if it
    * does not), or positive infinity if the projection of tk does not lie
    * within that of tj
    */
   private double containmentDeficit (
      TopSurface tj, TriangleLocator locj, TopSurface tk) {

      double[][] tf = new double[3][3];
      double[][] tg = new double[3][3];
      double dmax = Double.NEGATIVE_INFINITY;
      for (int[] trik : tk.tris) {
         double xmin = Double.POSITIVE_INFINITY;
         double ymin = Double.POSITIVE_INFINITY;
         double xmax = Double.NEGATIVE_INFINITY;
         double ymax = Double.NEGATIVE_INFINITY;
         for (int i=0; i<3; i++) {
            Point3d p = tk.pnts.get(trik[i]);
            tf[i][0] = p.x; tf[i][1] = p.y; tf[i][2] = p.z;
            xmin = Math.min (xmin, p.x); xmax = Math.max (xmax, p.x);
            ymin = Math.min (ymin, p.y); ymax = Math.max (ymax, p.y);
         }
         double areaF = 0.5*orient (tf[0][0], tf[0][1], tf[1][0], tf[1][1],
                                    tf[2][0], tf[2][1]);
         if (areaF <= 0) {
            return Double.POSITIVE_INFINITY;
         }
         double covered = 0;
         for (int ti : locj.candidates (xmin, ymin, xmax, ymax)) {
            int[] trij = tj.tris.get(ti);
            for (int i=0; i<3; i++) {
               Point3d p = tj.pnts.get(trij[i]);
               tg[i][0] = p.x; tg[i][1] = p.y; tg[i][2] = p.z;
            }
            if (orient (tg[0][0], tg[0][1], tg[1][0], tg[1][1],
                        tg[2][0], tg[2][1]) <= 0) {
               continue;
            }
            ArrayList<double[]> poly = clipTriangle (tf, tg);
            double area = polygonArea (poly);
            if (area <= 0) {
               continue;
            }
            double d = Double.NEGATIVE_INFINITY;
            for (double[] p : poly) {
               d = Math.max (d, interpolateZ (tf, p[0], p[1]) -
                                interpolateZ (tg, p[0], p[1]));
            }
            dmax = Math.max (dmax, d);
            covered += area;
         }
         if (covered < areaF*(1-1e-9)) {
            return Double.POSITIVE_INFINITY;
         }
      }
      return dmax;
   }

   /**
    * Sets up working data for mesh B: a triangulated copy, local vertex
    * coordinates, and leading faces. If myPruneBox is set, the copy is a
    * submesh containing only the leading faces that are not pruned (see
    * {@link #setPruneLeadingFaces}), plus the faces adjacent to them, so
    * that work after this depends only on the part of B near A.
    */
   private void initialize (PolygonalMesh meshB, RotationMatrix3d R) {
      if (!meshB.isTriangular()) {
         meshB = meshB.copy();
         meshB.triangulate();
      }
      ArrayList<Vertex3d> verts = meshB.getVertices();
      ArrayList<Face> faces = meshB.getFaces();
      int nv = verts.size();
      int nf = faces.size();

      // local coordinates of all of B's vertices, and the length scales,
      // which are computed from all of B so that they do not depend on
      // pruning
      Point3d[] pnts = new Point3d[nv];
      Point3d pmin = new Point3d (Double.POSITIVE_INFINITY,
                                  Double.POSITIVE_INFINITY,
                                  Double.POSITIVE_INFINITY);
      Point3d pmax = new Point3d (Double.NEGATIVE_INFINITY,
                                  Double.NEGATIVE_INFINITY,
                                  Double.NEGATIVE_INFINITY);
      for (int i=0; i<nv; i++) {
         Vertex3d v = verts.get(i);
         if (v.getIndex() != i) {
            throw new IllegalStateException (
               "Vertex index "+v.getIndex()+" does not equal list position "+i);
         }
         Point3d p = new Point3d();
         v.getWorldPoint (p);
         R.mulTranspose (p, p);
         pnts[i] = p;
         pmin.min (p);
         pmax.max (p);
      }
      myLength = pmin.distance (pmax);
      if (myMaxWallEdgeLength > 0) {
         myWallEdgeLen = myMaxWallEdgeLength;
      }
      else {
         double sum = 0;
         int cnt = 0;
         for (Face face : faces) {
            HalfEdge he0 = face.firstHalfEdge();
            HalfEdge he = he0;
            do {
               sum += he.length();
               cnt++;
               he = he.getNext();
            }
            while (he != he0);
         }
         myWallEdgeLen = (cnt > 0 ? sum/cnt : myLength);
      }

      myNumPruned = 0;
      boolean[] keep = null;     // faces of B whose leading status is kept
      boolean[] cand = null;     // possible front faces of B
      int[] faceMap = null;      // submesh face -> face of B
      if (myPruneBox == null) {
         myMeshB = meshB.copy();
         myPnts = pnts;
      }
      else {
         // Candidates are faces that might be leading, or front faces in
         // EnvelopeSweep, whose exact classification can differ from the
         // floating point test here by round-off
         double candCos = myMinLeadingCos - 1e-8;
         double[] box = myPruneBox;
         cand = new boolean[nf];
         boolean[] inV = new boolean[nv];
         Vector3d nrm = new Vector3d();
         for (int fi=0; fi<nf; fi++) {
            Face face = faces.get(fi);
            if (face.getIndex() != fi) {
               throw new IllegalStateException (
                  "Face index "+face.getIndex()+
                  " does not equal list position "+fi);
            }
            int[] idxs = face.getVertexIndices();
            computeNormal (nrm, pnts, idxs);
            if (nrm.z > candCos) {
               cand[fi] = true;
               if (faceOverlapsBox (pnts, idxs, box)) {
                  for (int vi : idxs) {
                     inV[vi] = true;
                  }
               }
            }
         }
         // keep candidates with a vertex in V, and include their neighbors
         keep = new boolean[nf];
         boolean[] include = new boolean[nf];
         for (int fi=0; fi<nf; fi++) {
            if (cand[fi]) {
               Face face = faces.get(fi);
               HalfEdge he0 = face.firstHalfEdge();
               HalfEdge he = he0;
               do {
                  if (inV[he.head.getIndex()]) {
                     keep[fi] = true;
                     break;
                  }
                  he = he.getNext();
               }
               while (he != he0);
               if (keep[fi]) {
                  include[fi] = true;
                  he = he0;
                  do {
                     if (he.opposite != null) {
                        include[he.opposite.getFace().getIndex()] = true;
                     }
                     he = he.getNext();
                  }
                  while (he != he0);
               }
            }
         }
         // build the submesh, preserving the order of vertices and faces
         int ninc = 0;
         boolean[] used = new boolean[nv];
         for (int fi=0; fi<nf; fi++) {
            if (include[fi]) {
               ninc++;
               for (int vi : faces.get(fi).getVertexIndices()) {
                  used[vi] = true;
               }
            }
         }
         ArrayList<Integer> subFaces = new ArrayList<>();
         if (ninc == nf) {
            myMeshB = meshB.copy();
            myPnts = pnts;
            for (int fi=0; fi<nf; fi++) {
               subFaces.add (fi);
            }
         }
         else {
            myMeshB = new PolygonalMesh();
            int[] vtxMap = new int[nv];
            ArrayList<Point3d> subPnts = new ArrayList<>();
            for (int vi=0; vi<nv; vi++) {
               if (used[vi]) {
                  vtxMap[vi] = subPnts.size();
                  subPnts.add (pnts[vi]);
                  myMeshB.addVertex (verts.get(vi).getPosition());
               }
            }
            for (int fi=0; fi<nf; fi++) {
               if (include[fi]) {
                  int[] idxs = faces.get(fi).getVertexIndices();
                  for (int k=0; k<idxs.length; k++) {
                     idxs[k] = vtxMap[idxs[k]];
                  }
                  myMeshB.addFace (idxs);
                  subFaces.add (fi);
               }
            }
            myMeshB.setMeshToWorld (meshB.getMeshToWorld());
            myPnts = subPnts.toArray (new Point3d[0]);
         }
         faceMap = new int[subFaces.size()];
         for (int k=0; k<faceMap.length; k++) {
            faceMap[k] = subFaces.get(k);
         }
      }
      ArrayList<Face> bfaces = faces;
      faces = myMeshB.getFaces();

      myFaceIdxs = new HashMap<>();
      myLeading = new boolean[faces.size()];
      myPruned = new boolean[faces.size()];
      Vector3d nrm = new Vector3d();
      for (int fi=0; fi<faces.size(); fi++) {
         Face face = faces.get(fi);
         myFaceIdxs.put (face, fi);
         int[] idxs = face.getVertexIndices();
         computeNormal (nrm, idxs);
         if (nrm.z > myMinLeadingCos) {
            myLeading[fi] = true;
         }
         if (faceMap != null && !keep[faceMap[fi]] && cand[faceMap[fi]]) {
            // pruned: not leading, and never a front face in EnvelopeSweep
            myLeading[fi] = false;
            myPruned[fi] = true;
         }
      }
      if (keep != null) {
         // count the leading faces of B that were pruned
         for (int fi=0; fi<nf; fi++) {
            if (cand[fi] && !keep[fi]) {
               computeNormal (nrm, pnts, bfaces.get(fi).getVertexIndices());
               if (nrm.z > myMinLeadingCos) {
                  myNumPruned++;
               }
            }
         }
      }
   }

   /**
    * Returns true if the bounds of a face overlap the prune box {xmin, ymin,
    * zmin, xmax, ymax}. The box is unbounded in +z, since the volume swept
    * by a face extends only in -z.
    */
   private static boolean faceOverlapsBox (
      Point3d[] pnts, int[] idxs, double[] box) {
      double xmin = Double.POSITIVE_INFINITY;
      double ymin = Double.POSITIVE_INFINITY;
      double xmax = Double.NEGATIVE_INFINITY;
      double ymax = Double.NEGATIVE_INFINITY;
      double zmax = Double.NEGATIVE_INFINITY;
      for (int vi : idxs) {
         Point3d p = pnts[vi];
         xmin = Math.min (xmin, p.x);
         ymin = Math.min (ymin, p.y);
         xmax = Math.max (xmax, p.x);
         ymax = Math.max (ymax, p.y);
         zmax = Math.max (zmax, p.z);
      }
      return (xmin <= box[3] && xmax >= box[0] &&
              ymin <= box[4] && ymax >= box[1] && zmax >= box[2]);
   }

   /**
    * If pruning, raises ulow (in local coordinates, where z = u) to lie
    * just below both A and the submesh of B, so that walls do not descend
    * needlessly far. The margin is computed as in {@link
    * #computeBottomLevel}. Otherwise, returns ulow unchanged.
    */
   private double adjustBottomLevel (double ulow) {
      if (myPruneBox == null) {
         return ulow;
      }
      double min = myPruneMinA;
      double max = myPruneMaxA;
      for (Point3d p : myPnts) {
         min = Math.min (min, p.z);
         max = Math.max (max, p.z);
      }
      double margin = 0.05*(max-min) + MAX_MITER*myClearance;
      return Math.max (ulow, min - margin);
   }

   /**
    * Sets myBottomLevel to the level at which the swept volume is
    * truncated, after any adjustment by {@link #adjustBottomLevel}, and
    * returns it.
    */
   private double setBottomLevel (double ulow) {
      myBottomLevel = adjustBottomLevel (ulow);
      return myBottomLevel;
   }

   /**
    * Returns true if any face of B is leading.
    */
   private boolean anyLeading() {
      for (boolean l : myLeading) {
         if (l) {
            return true;
         }
      }
      return false;
   }

   /**
    * Computes the prune box {xmin, ymin, zmin, xmax, ymax} of A's vertices
    * in a frame with rotation R relative to world, enlarged by pad, and
    * stores A's z range in that frame in myPruneMinA and myPruneMaxA.
    */
   private double[] computePruneBox (
      PolygonalMesh mesh, RotationMatrix3d R, double pad) {
      double[] b = new double[] {
         Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
         Double.POSITIVE_INFINITY,
         Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
      double zmax = Double.NEGATIVE_INFINITY;
      Point3d p = new Point3d();
      for (Vertex3d v : mesh.getVertices()) {
         v.getWorldPoint (p);
         R.mulTranspose (p, p);
         b[0] = Math.min (b[0], p.x);
         b[1] = Math.min (b[1], p.y);
         b[2] = Math.min (b[2], p.z);
         b[3] = Math.max (b[3], p.x);
         b[4] = Math.max (b[4], p.y);
         zmax = Math.max (zmax, p.z);
      }
      myPruneMinA = b[2];
      myPruneMaxA = zmax;
      b[0] -= pad;
      b[1] -= pad;
      b[2] -= pad;
      b[3] += pad;
      b[4] += pad;
      return b;
   }

   private static void computeNormal (
      Vector3d nrm, Point3d[] pnts, int[] idxs) {
      Vector3d d1 = new Vector3d();
      Vector3d d2 = new Vector3d();
      d1.sub (pnts[idxs[1]], pnts[idxs[0]]);
      d2.sub (pnts[idxs[2]], pnts[idxs[0]]);
      nrm.cross (d1, d2);
      double mag = nrm.norm();
      if (mag == 0) {
         nrm.setZero();
      }
      else {
         nrm.scale (1/mag);
      }
   }

   private void computeNormal (Vector3d nrm, int[] idxs) {
      Vector3d d1 = new Vector3d();
      Vector3d d2 = new Vector3d();
      d1.sub (myPnts[idxs[1]], myPnts[idxs[0]]);
      d2.sub (myPnts[idxs[2]], myPnts[idxs[0]]);
      nrm.cross (d1, d2);
      double mag = nrm.norm();
      if (mag == 0) {
         nrm.setZero();
      }
      else {
         nrm.scale (1/mag);
      }
   }

   private int faceIndex (Face face) {
      Integer idx = myFaceIdxs.get (face);
      return idx != null ? idx : -1;
   }

   /**
    * Partitions a set of faces into subsets connected by shared edges.
    */
   private ArrayList<ArrayList<Integer>> findConnectedPatches (
      ArrayList<Integer> faceIdxs) {

      HashSet<Integer> remaining = new HashSet<>(faceIdxs);
      ArrayList<ArrayList<Integer>> patches = new ArrayList<>();
      ArrayList<Face> faces = myMeshB.getFaces();
      for (int fi : faceIdxs) {
         if (!remaining.remove (fi)) {
            continue;
         }
         ArrayList<Integer> patch = new ArrayList<>();
         LinkedList<Integer> queue = new LinkedList<>();
         queue.add (fi);
         while (!queue.isEmpty()) {
            int fj = queue.poll();
            patch.add (fj);
            HalfEdge he0 = faces.get(fj).firstHalfEdge();
            HalfEdge he = he0;
            do {
               if (he.opposite != null) {
                  int fk = faceIndex (he.opposite.getFace());
                  if (remaining.remove (fk)) {
                     queue.add (fk);
                  }
               }
               he = he.getNext();
            }
            while (he != he0);
         }
         patches.add (patch);
      }
      return patches;
   }

   /**
    * Accepts a patch, along with its top surface, if it projects one-to-one
    * onto the plane perpendicular to u. Otherwise, the patch is divided,
    * first by partitioning it into regions whose faces do not overlap in
    * projection, and, if that does not help (e.g., because the patch
    * touches itself at a vertex), by bisection.
    */
   private void processPatch (
      ArrayList<Integer> patch, ArrayList<ArrayList<Integer>> patches,
      ArrayList<TopSurface> tops) {

      myPinchVertex = -1;
      TopSurface top = buildTopSurface (patch);
      int pinch = myPinchVertex;
      if (top != null && top.projectsOneToOne()) {
         patches.add (patch);
         tops.add (top);
      }
      else if (patch.size() == 1) {
         // shouldn't happen; accept the patch anyway if possible
         myNumFailedPatches++;
         if (top != null) {
            patches.add (patch);
            tops.add (top);
         }
      }
      else {
         myNumSplits++;
         ArrayList<ArrayList<Integer>> regions =
            removeHiddenFaces (growRegions (patch));
         if (regions.size() == 1 && regions.get(0).size() == patch.size()) {
            regions = new ArrayList<>();
            ArrayList<ArrayList<Integer>> halves = null;
            if (pinch != -1) {
               halves = bisectAtVertex (patch, pinch);
            }
            if (halves == null) {
               halves = bisect (patch);
            }
            for (ArrayList<Integer> half : halves) {
               regions.addAll (findConnectedPatches (half));
            }
         }
         for (ArrayList<Integer> region : regions) {
            processPatch (region, patches, tops);
         }
      }
   }

   /**
    * Partitions a patch into connected regions whose faces do not overlap
    * when projected onto the xy plane. Each region is grown greedily from
    * the highest remaining face, adding adjacent faces that do not overlap
    * any face already in the region. Faces are added in order of decreasing
    * height, so that where the patch overlaps itself, the upper layer
    * (which determines the swept volume) tends to be claimed first, and the
    * lower faces left over are often hidden and can be removed. A uniform
    * grid is used to accelerate the overlap tests.
    */
   private ArrayList<ArrayList<Integer>> growRegions (ArrayList<Integer> patch) {
      ArrayList<Face> faces = myMeshB.getFaces();
      // grid cell size: mean projected edge length
      double h = meanProjectedEdgeLength (patch);

      HashMap<Integer,Double> heights = new HashMap<>();
      for (int fi : patch) {
         double[][] tri = faceTriangle (fi);
         heights.put (fi, (tri[0][2]+tri[1][2]+tri[2][2])/3);
      }
      LinkedHashSet<Integer> remaining = new LinkedHashSet<>(patch);
      ArrayList<ArrayList<Integer>> regions = new ArrayList<>();
      while (!remaining.isEmpty()) {
         int seed = -1;
         for (int fi : remaining) {
            if (seed == -1 || heights.get(fi) > heights.get(seed)) {
               seed = fi;
            }
         }
         ArrayList<Integer> region = new ArrayList<>();
         HashSet<Integer> visited = new HashSet<>();
         HashMap<Long,ArrayList<Integer>> grid = new HashMap<>();
         PriorityQueue<Integer> queue = new PriorityQueue<>(
            (a, b) -> Double.compare (heights.get(b), heights.get(a)));
         visited.add (seed);
         queue.add (seed);
         while (!queue.isEmpty()) {
            int fi = queue.poll();
            if (overlapsGrid (grid, fi, h)) {
               continue;
            }
            region.add (fi);
            addToGrid (grid, fi, h);
            HalfEdge he0 = faces.get(fi).firstHalfEdge();
            HalfEdge he = he0;
            do {
               if (he.opposite != null) {
                  int fj = faceIndex (he.opposite.getFace());
                  if (remaining.contains (fj) && visited.add (fj)) {
                     queue.add (fj);
                  }
               }
               he = he.getNext();
            }
            while (he != he0);
         }
         remaining.removeAll (region);
         regions.add (region);
      }
      return regions;
   }

   /**
    * Removes, from each region after the first, faces that are hidden
    * beneath the faces of preceding regions, in the sense that their
    * projection is entirely covered by those faces, which lie above them.
    * Such faces do not contribute to the swept volume. The remaining faces
    * are returned as connected regions.
    */
   private ArrayList<ArrayList<Integer>> removeHiddenFaces (
      ArrayList<ArrayList<Integer>> regions) {

      ArrayList<ArrayList<Integer>> result = new ArrayList<>();
      if (regions.size() < 2) {
         result.addAll (regions);
         return result;
      }
      ArrayList<Integer> all = new ArrayList<>();
      for (ArrayList<Integer> region : regions) {
         all.addAll (region);
      }
      double h = meanProjectedEdgeLength (all);
      HashMap<Long,ArrayList<Integer>> grid = new HashMap<>();
      for (int k=0; k<regions.size(); k++) {
         ArrayList<Integer> kept = new ArrayList<>();
         for (int fi : regions.get(k)) {
            if (k == 0 || !isHidden (fi, grid, h)) {
               kept.add (fi);
            }
         }
         for (int fi : kept) {
            addToGrid (grid, fi, h);
         }
         result.addAll (findConnectedPatches (kept));
      }
      return result;
   }

   private double meanProjectedEdgeLength (ArrayList<Integer> faceIdxs) {
      ArrayList<Face> faces = myMeshB.getFaces();
      double sum = 0;
      for (int fi : faceIdxs) {
         int[] idxs = faces.get(fi).getVertexIndices();
         for (int k=0; k<3; k++) {
            Point3d p0 = myPnts[idxs[k]];
            Point3d p1 = myPnts[idxs[(k+1)%3]];
            sum += Math.hypot (p1.x-p0.x, p1.y-p0.y);
         }
      }
      return Math.max (sum/(3*faceIdxs.size()), 1e-8*myLength);
   }

   /**
    * Returns the vertices of a face, projected onto the xy plane, with z
    * values.
    */
   private double[][] faceTriangle (int fi) {
      int[] idxs = myMeshB.getFaces().get(fi).getVertexIndices();
      double[][] tri = new double[3][];
      for (int k=0; k<3; k++) {
         Point3d p = myPnts[idxs[k]];
         tri[k] = new double[] { p.x, p.y, p.z };
      }
      return tri;
   }

   /**
    * Interpolates the z value of a (non-vertical) triangle at (x, y).
    */
   private static double interpolateZ (double[][] tri, double x, double y) {
      double a = orient (tri[0][0], tri[0][1], tri[1][0], tri[1][1],
                         tri[2][0], tri[2][1]);
      double w0 = orient (x, y, tri[1][0], tri[1][1], tri[2][0], tri[2][1])/a;
      double w1 = orient (tri[0][0], tri[0][1], x, y, tri[2][0], tri[2][1])/a;
      return w0*tri[0][2] + w1*tri[1][2] + (1-w0-w1)*tri[2][2];
   }

   /**
    * Determines whether a face is hidden beneath the faces stored in a grid,
    * by clipping its projection against each overlapping face, and checking
    * that the clipped pieces cover its entire area, with the overlapping
    * faces lying above it at every piece vertex. Since the faces in the grid
    * do not overlap one another in projection, the pieces are disjoint.
    */
   private boolean isHidden (
      int fi, HashMap<Long,ArrayList<Integer>> grid, double h) {

      double[][] tf = faceTriangle (fi);
      double areaF = 0.5*orient (tf[0][0], tf[0][1], tf[1][0], tf[1][1],
                                 tf[2][0], tf[2][1]);
      double ztol = 1e-10*myLength;
      double covered = 0;
      double[] b = faceBounds2d (fi);
      HashSet<Integer> checked = new HashSet<>();
      for (long ix=(long)Math.floor(b[0]/h); ix<=(long)Math.floor(b[2]/h); ix++) {
         for (long iy=(long)Math.floor(b[1]/h); iy<=(long)Math.floor(b[3]/h); iy++) {
            ArrayList<Integer> list = grid.get (cellKey (ix, iy));
            if (list == null) {
               continue;
            }
            for (int fj : list) {
               if (!checked.add (fj)) {
                  continue;
               }
               double[][] tg = faceTriangle (fj);
               ArrayList<double[]> poly = clipTriangle (tf, tg);
               double area = polygonArea (poly);
               if (area <= 0) {
                  continue;
               }
               for (double[] p : poly) {
                  if (interpolateZ (tg, p[0], p[1]) <
                      interpolateZ (tf, p[0], p[1]) + ztol) {
                     return false;
                  }
               }
               covered += area;
            }
         }
      }
      return covered >= areaF*(1-1e-9);
   }

   /**
    * Clips the xy projection of triangle tf against the (counter-clockwise)
    * xy projection of triangle tg, using Sutherland-Hodgman clipping.
    */
   private static ArrayList<double[]> clipTriangle (
      double[][] tf, double[][] tg) {

      ArrayList<double[]> poly = new ArrayList<>();
      for (double[] p : tf) {
         poly.add (new double[] { p[0], p[1] });
      }
      for (int k=0; k<3 && poly.size() > 0; k++) {
         double[] a = tg[k];
         double[] c = tg[(k+1)%3];
         ArrayList<double[]> out = new ArrayList<>();
         int n = poly.size();
         for (int i=0; i<n; i++) {
            double[] p = poly.get(i);
            double[] q = poly.get((i+1)%n);
            double sp = orient (a[0], a[1], c[0], c[1], p[0], p[1]);
            double sq = orient (a[0], a[1], c[0], c[1], q[0], q[1]);
            if (sp >= 0) {
               out.add (p);
            }
            if ((sp >= 0) != (sq >= 0)) {
               double t = sp/(sp-sq);
               out.add (new double[] {
                     p[0] + t*(q[0]-p[0]), p[1] + t*(q[1]-p[1]) });
            }
         }
         poly = out;
      }
      return poly;
   }

   private static double polygonArea (ArrayList<double[]> poly) {
      double a = 0;
      int n = poly.size();
      for (int i=0; i<n; i++) {
         double[] p = poly.get(i);
         double[] q = poly.get((i+1)%n);
         a += p[0]*q[1] - q[0]*p[1];
      }
      return a/2;
   }

   private double[] faceBounds2d (int fi) {
      int[] idxs = myMeshB.getFaces().get(fi).getVertexIndices();
      double[] b = new double[] {
         Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
         Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
      for (int vi : idxs) {
         Point3d p = myPnts[vi];
         b[0] = Math.min (b[0], p.x);
         b[1] = Math.min (b[1], p.y);
         b[2] = Math.max (b[2], p.x);
         b[3] = Math.max (b[3], p.y);
      }
      return b;
   }

   private static long cellKey (long ix, long iy) {
      return (ix << 32) ^ (iy & 0xffffffffL);
   }

   private void addToGrid (
      HashMap<Long,ArrayList<Integer>> grid, int fi, double h) {
      double[] b = faceBounds2d (fi);
      for (long ix=(long)Math.floor(b[0]/h); ix<=(long)Math.floor(b[2]/h); ix++) {
         for (long iy=(long)Math.floor(b[1]/h); iy<=(long)Math.floor(b[3]/h); iy++) {
            long key = cellKey (ix, iy);
            ArrayList<Integer> list = grid.get (key);
            if (list == null) {
               list = new ArrayList<>();
               grid.put (key, list);
            }
            list.add (fi);
         }
      }
   }

   private boolean overlapsGrid (
      HashMap<Long,ArrayList<Integer>> grid, int fi, double h) {
      double[] b = faceBounds2d (fi);
      HashSet<Integer> checked = new HashSet<>();
      for (long ix=(long)Math.floor(b[0]/h); ix<=(long)Math.floor(b[2]/h); ix++) {
         for (long iy=(long)Math.floor(b[1]/h); iy<=(long)Math.floor(b[3]/h); iy++) {
            ArrayList<Integer> list = grid.get (cellKey (ix, iy));
            if (list != null) {
               for (int fj : list) {
                  if (checked.add (fj) && trianglesOverlap2d (fi, fj)) {
                     return true;
                  }
               }
            }
         }
      }
      return false;
   }

   /**
    * Tests whether the interiors of two faces overlap when projected onto
    * the xy plane, using the separating axis theorem. Faces which only touch
    * along an edge or at a vertex are not considered to overlap.
    */
   private boolean trianglesOverlap2d (int fi, int fj) {
      ArrayList<Face> faces = myMeshB.getFaces();
      int[] ia = faces.get(fi).getVertexIndices();
      int[] ib = faces.get(fj).getVertexIndices();
      Point3d[] ta = new Point3d[] {
         myPnts[ia[0]], myPnts[ia[1]], myPnts[ia[2]] };
      Point3d[] tb = new Point3d[] {
         myPnts[ib[0]], myPnts[ib[1]], myPnts[ib[2]] };
      return !separated2d (ta, tb) && !separated2d (tb, ta);
   }

   /**
    * Returns true if one of the edge normals of triangle ta gives a
    * separating axis between ta and tb.
    */
   private boolean separated2d (Point3d[] ta, Point3d[] tb) {
      double eps = 1e-10*myLength;
      for (int k=0; k<3; k++) {
         Point3d p0 = ta[k];
         Point3d p1 = ta[(k+1)%3];
         double nx = p1.y-p0.y;
         double ny = p0.x-p1.x;
         double mag = Math.hypot (nx, ny);
         if (mag == 0) {
            continue;
         }
         nx /= mag;
         ny /= mag;
         double amin = Double.POSITIVE_INFINITY;
         double amax = Double.NEGATIVE_INFINITY;
         double bmin = Double.POSITIVE_INFINITY;
         double bmax = Double.NEGATIVE_INFINITY;
         for (int j=0; j<3; j++) {
            double sa = nx*ta[j].x + ny*ta[j].y;
            double sb = nx*tb[j].x + ny*tb[j].y;
            amin = Math.min (amin, sa);
            amax = Math.max (amax, sa);
            bmin = Math.min (bmin, sb);
            bmax = Math.max (bmax, sb);
         }
         if (amax <= bmin+eps || bmax <= amin+eps) {
            return true;
         }
      }
      return false;
   }

   /**
    * Splits a patch that touches itself at vertex v into two halves, by a
    * line through v in the xy plane chosen to separate the two fans of
    * patch faces that meet at v. The line is perpendicular to the
    * difference between the mean directions from v of the fans' face
    * centroids. Splitting about the median instead (see {@link #bisect})
    * can repeatedly leave v inside one half, producing many small patches.
    * Returns null if v does not have two fans or a half would be empty.
    */
   private ArrayList<ArrayList<Integer>> bisectAtVertex (
      ArrayList<Integer> patch, int v) {

      ArrayList<Face> faces = myMeshB.getFaces();
      HashSet<Integer> fset = new HashSet<>(patch);
      Vertex3d vtx = myMeshB.getVertex (v);
      // faces around v in cyclic order, starting with a non-patch face, so
      // that runs of patch faces (fans) do not wrap around
      ArrayList<Integer> star = new ArrayList<>();
      Iterator<HalfEdge> it = vtx.getIncidentHalfEdges();
      if (!it.hasNext()) {
         return null;
      }
      HalfEdge he0 = it.next(); // head is v
      HalfEdge he = he0;
      do {
         star.add (faceIndex (he.getFace()));
         he = he.getNext().opposite;
      }
      while (he != null && he != he0 && star.size() <= faces.size());
      if (he != he0) {
         return null;
      }
      int n = star.size();
      int k0 = -1;
      for (int k=0; k<n; k++) {
         if (!fset.contains (star.get(k))) {
            k0 = k;
            break;
         }
      }
      if (k0 == -1) {
         return null;
      }
      // mean centroid directions of the first two fans
      Point3d pv = myPnts[v];
      ArrayList<Vector2d> dirs = new ArrayList<>();
      Vector2d d = null;
      for (int j=1; j<=n; j++) {
         int fi = star.get((k0+j)%n);
         if (fset.contains (fi)) {
            if (d == null) {
               d = new Vector2d();
               dirs.add (d);
            }
            double[] c = faceCentroid2d (fi);
            Vector2d u = new Vector2d (c[0]-pv.x, c[1]-pv.y);
            double mag = u.norm();
            if (mag > 0) {
               d.scaledAdd (1/mag, u);
            }
         }
         else {
            d = null;
         }
      }
      if (dirs.size() < 2) {
         return null;
      }
      Vector2d a = new Vector2d();
      a.sub (dirs.get(0), dirs.get(1));
      if (a.norm() == 0) {
         return null;
      }
      ArrayList<ArrayList<Integer>> halves = new ArrayList<>();
      halves.add (new ArrayList<>());
      halves.add (new ArrayList<>());
      for (int fi : patch) {
         double[] c = faceCentroid2d (fi);
         double s = (c[0]-pv.x)*a.x + (c[1]-pv.y)*a.y;
         halves.get (s >= 0 ? 0 : 1).add (fi);
      }
      if (halves.get(0).isEmpty() || halves.get(1).isEmpty()) {
         return null;
      }
      return halves;
   }

   private double[] faceCentroid2d (int fi) {
      int[] idxs = myMeshB.getFaces().get(fi).getVertexIndices();
      double[] c = new double[2];
      for (int vi : idxs) {
         c[0] += myPnts[vi].x/idxs.length;
         c[1] += myPnts[vi].y/idxs.length;
      }
      return c;
   }

   /**
    * Splits a patch into two halves, about the median of its projected face
    * centroids along whichever of x or y has the larger extent.
    */
   private ArrayList<ArrayList<Integer>> bisect (ArrayList<Integer> patch) {
      ArrayList<Face> faces = myMeshB.getFaces();
      int n = patch.size();
      double[] cx = new double[n];
      double[] cy = new double[n];
      double xmin = Double.POSITIVE_INFINITY, xmax = Double.NEGATIVE_INFINITY;
      double ymin = Double.POSITIVE_INFINITY, ymax = Double.NEGATIVE_INFINITY;
      for (int k=0; k<n; k++) {
         int[] idxs = faces.get(patch.get(k)).getVertexIndices();
         for (int vi : idxs) {
            cx[k] += myPnts[vi].x/3;
            cy[k] += myPnts[vi].y/3;
         }
         xmin = Math.min (xmin, cx[k]);
         xmax = Math.max (xmax, cx[k]);
         ymin = Math.min (ymin, cy[k]);
         ymax = Math.max (ymax, cy[k]);
      }
      double[] c = (xmax-xmin >= ymax-ymin) ? cx : cy;
      Integer[] order = new Integer[n];
      for (int k=0; k<n; k++) {
         order[k] = k;
      }
      Arrays.sort (order, (a, b) -> Double.compare (c[a], c[b]));
      ArrayList<ArrayList<Integer>> halves = new ArrayList<>();
      halves.add (new ArrayList<>());
      halves.add (new ArrayList<>());
      for (int k=0; k<n; k++) {
         halves.get (k < n/2 ? 0 : 1).add (patch.get(order[k]));
      }
      return halves;
   }

   /**
    * Top surface of a patch solid, in local coordinates: the patch faces,
    * plus any ears added by notch filling. The boundary loops
    * are ordered so that the surface lies on their left when viewed from
    * above.
    */
   private class TopSurface {
      ArrayList<Point3d> pnts = new ArrayList<>();
      ArrayList<int[]> tris = new ArrayList<>();
      ArrayList<int[]> loops = new ArrayList<>();

      int addPoint (double x, double y, double z) {
         pnts.add (new Point3d (x, y, z));
         return pnts.size()-1;
      }

      /**
       * Checks that the surface projects one-to-one onto the xy plane. This
       * is true if all triangles have positive projected area, the boundary
       * loops are simple and mutually non-intersecting, and the winding
       * number just to the left of each loop is 1.
       */
      boolean projectsOneToOne() {
         double areaTol = 1e-14*myLength*myLength;
         for (int[] tri : tris) {
            if (area2d (pnts.get(tri[0]), pnts.get(tri[1]),
                        pnts.get(tri[2])) <= areaTol) {
               return false;
            }
         }
         if (loopsIntersect (pnts, loops)) {
            return false;
         }
         for (int[] loop : loops) {
            // test point just to the left of the first segment
            Point3d p0 = pnts.get(loop[0]);
            Point3d p1 = pnts.get(loop[1]);
            double dx = p1.x-p0.x;
            double dy = p1.y-p0.y;
            double len = Math.hypot (dx, dy);
            double eps = Math.min (1e-6*myLength, 1e-3*len)/len;
            double qx = (p0.x+p1.x)/2 - eps*dy;
            double qy = (p0.y+p1.y)/2 + eps*dx;
            if (windingNumber (qx, qy) != 1) {
               return false;
            }
         }
         return true;
      }

      int windingNumber (double qx, double qy) {
         int wn = 0;
         for (int[] loop : loops) {
            for (int i=0; i<loop.length; i++) {
               Point3d a = pnts.get(loop[i]);
               Point3d b = pnts.get(loop[(i+1)%loop.length]);
               if (a.y <= qy) {
                  if (b.y > qy && orient (a.x, a.y, b.x, b.y, qx, qy) > 0) {
                     wn++;
                  }
               }
               else {
                  if (b.y <= qy && orient (a.x, a.y, b.x, b.y, qx, qy) < 0) {
                     wn--;
                  }
               }
            }
         }
         return wn;
      }

      /**
       * Creates the patch solid, consisting of this top surface, vertical
       * walls descending from its boundary loops to z = zlow, and a bottom
       * cap at z = zlow formed by projecting the top surface.
       * The walls are divided axially so that their triangles are not much
       * longer than the target wall edge length: each column (below a loop
       * vertex) has its own number of rows, according to its height, and
       * adjacent columns are joined by a strip of triangles. The solid is
       * returned in world coordinates.
       */
      PolygonalMesh createSolid (double zlow, RotationMatrix3d R) {
         PolygonalMesh mesh = new PolygonalMesh();
         int np = pnts.size();
         Vertex3d[] top = new Vertex3d[np];
         Vertex3d[] bot = new Vertex3d[np];
         Point3d pw = new Point3d();
         for (int i=0; i<np; i++) {
            Point3d p = pnts.get(i);
            R.mul (pw, p);
            top[i] = mesh.addVertex (pw);
         }
         for (int[] tri : tris) {
            mesh.addFace (top[tri[0]], top[tri[1]], top[tri[2]]);
         }
         for (int i=0; i<np; i++) {
            Point3d p = pnts.get(i);
            pw.set (p.x, p.y, zlow);
            R.mul (pw, pw);
            bot[i] = mesh.addVertex (pw);
         }
         for (int[] tri : tris) {
            mesh.addFace (bot[tri[0]], bot[tri[2]], bot[tri[1]]);
         }
         for (int[] loop : loops) {
            int n = loop.length;
            // vertex columns for each loop point, from bottom to top. The
            // rows are spaced by the target wall edge length, measured from
            // the top surface, with the remainder taken up by the bottom
            // row, so that the walls near B do not depend on zlow (and
            // hence on how far B is inserted into A).
            Vertex3d[][] cols = new Vertex3d[n][];
            double[][] cz = new double[n][];
            for (int i=0; i<n; i++) {
               Point3d p = pnts.get(loop[i]);
               int nrows = Math.max (
                  1, (int)Math.floor ((p.z-zlow)/myWallEdgeLen));
               cols[i] = new Vertex3d[nrows+1];
               cz[i] = new double[nrows+1];
               cz[i][0] = zlow;
               for (int r=1; r<=nrows; r++) {
                  cz[i][r] = p.z - (nrows-r)*myWallEdgeLen;
               }
               if (bot[loop[i]] == null) {
                  pw.set (p.x, p.y, zlow);
                  R.mul (pw, pw);
                  bot[loop[i]] = mesh.addVertex (pw);
               }
               cols[i][0] = bot[loop[i]];
               cols[i][nrows] = top[loop[i]];
               for (int r=1; r<nrows; r++) {
                  pw.set (p.x, p.y, cz[i][r]);
                  R.mul (pw, pw);
                  cols[i][r] = mesh.addVertex (pw);
               }
            }
            // triangulate the strip between each pair of adjacent columns
            // by advancing up whichever column has the lower next vertex
            for (int i=0; i<n; i++) {
               Vertex3d[] ca = cols[i];
               Vertex3d[] cb = cols[(i+1)%n];
               int ra = 0;
               int rb = 0;
               int na = ca.length-1;
               int nb = cb.length-1;
               while (ra < na || rb < nb) {
                  if (rb < nb && (ra == na ||
                                  cz[(i+1)%n][rb+1] <= cz[i][ra+1])) {
                     mesh.addFace (ca[ra], cb[rb], cb[rb+1]);
                     rb++;
                  }
                  else {
                     mesh.addFace (ca[ra], cb[rb], ca[ra+1]);
                     ra++;
                  }
               }
            }
         }
         return mesh;
      }
   }

   /**
    * Checks for intersections between non-adjacent segments of a set of
    * loops, using a sweep along x.
    */
   private static boolean loopsIntersect (
      ArrayList<Point3d> pnts, ArrayList<int[]> loops) {
      return loopsIntersect (pnts, loops, null);
   }

   /**
    * Checks for intersections between non-adjacent segments of a set of
    * loops. If {@code verts} is non-null, all intersections are found and
    * the end points of the intersecting segments are added to it; otherwise,
    * the method returns as soon as one is found.
    */
   private static boolean loopsIntersect (
      ArrayList<Point3d> pnts, ArrayList<int[]> loops, HashSet<Integer> verts) {
      boolean found = false;
      int nsegs = 0;
      for (int[] loop : loops) {
         nsegs += loop.length;
      }
      int[] sa = new int[nsegs];
      int[] sb = new int[nsegs];
      double[] xlo = new double[nsegs];
      int k = 0;
      for (int[] loop : loops) {
         for (int i=0; i<loop.length; i++) {
            sa[k] = loop[i];
            sb[k] = loop[(i+1)%loop.length];
            xlo[k] = Math.min (pnts.get(sa[k]).x, pnts.get(sb[k]).x);
            k++;
         }
      }
      Integer[] order = new Integer[nsegs];
      for (k=0; k<nsegs; k++) {
         order[k] = k;
      }
      Arrays.sort (order, (a, b) -> Double.compare (xlo[a], xlo[b]));
      for (int i=0; i<nsegs; i++) {
         int si = order[i];
         Point3d a = pnts.get(sa[si]);
         Point3d b = pnts.get(sb[si]);
         double xhi = Math.max (a.x, b.x);
         double ylo = Math.min (a.y, b.y);
         double yhi = Math.max (a.y, b.y);
         for (int j=i+1; j<nsegs && xlo[order[j]] <= xhi; j++) {
            int sj = order[j];
            if (sa[sj] == sa[si] || sa[sj] == sb[si] ||
                sb[sj] == sa[si] || sb[sj] == sb[si]) {
               continue; // adjacent segments
            }
            Point3d c = pnts.get(sa[sj]);
            Point3d d = pnts.get(sb[sj]);
            if (Math.max (c.y, d.y) < ylo || Math.min (c.y, d.y) > yhi) {
               continue;
            }
            if (segmentsIntersect (a, b, c, d)) {
               if (verts == null) {
                  return true;
               }
               found = true;
               verts.add (sa[si]); verts.add (sb[si]);
               verts.add (sa[sj]); verts.add (sb[sj]);
            }
         }
      }
      return found;
   }

   /**
    * Builds the top surface for a patch. Returns {@code null} if the patch
    * boundary is not well-formed (e.g., if the patch touches itself at a
    * vertex) or the patch overlaps itself in projection.
    */
   private TopSurface buildTopSurface (ArrayList<Integer> patch) {
      ArrayList<Face> faces = myMeshB.getFaces();
      HashSet<Integer> fset = new HashSet<>(patch);
      TopSurface top = new TopSurface();

      // add patch vertices and faces
      HashMap<Integer,Integer> vmap = new HashMap<>();
      for (int fi : patch) {
         int[] idxs = faces.get(fi).getVertexIndices();
         int[] tri = new int[3];
         for (int k=0; k<3; k++) {
            Integer ti = vmap.get (idxs[k]);
            if (ti == null) {
               Point3d p = myPnts[idxs[k]];
               ti = top.addPoint (p.x, p.y, p.z);
               vmap.put (idxs[k], ti);
            }
            tri[k] = ti;
         }
         top.tris.add (tri);
      }

      // find boundary half-edges, keyed by tail vertex
      HashMap<Integer,HalfEdge> outgoing = new HashMap<>();
      for (int fi : patch) {
         HalfEdge he0 = faces.get(fi).firstHalfEdge();
         HalfEdge he = he0;
         do {
            if (he.opposite == null ||
                !fset.contains (faceIndex (he.opposite.getFace()))) {
               if (outgoing.put (he.tail.getIndex(), he) != null) {
                  // patch touches itself at a vertex
                  myPinchVertex = he.tail.getIndex();
                  return null;
               }
            }
            he = he.getNext();
         }
         while (he != he0);
      }

      // chain boundary half-edges into loops. For each loop edge, also
      // record whether it is a "cut" edge, adjacent to a leading face in
      // another patch, as opposed to a silhouette edge.
      ArrayList<int[]> patchLoops = new ArrayList<>();
      ArrayList<boolean[]> cutEdges = new ArrayList<>();
      while (!outgoing.isEmpty()) {
         Iterator<HalfEdge> it = outgoing.values().iterator();
         HalfEdge he = it.next();
         it.remove();
         ArrayList<Integer> loop = new ArrayList<>();
         ArrayList<Boolean> cuts = new ArrayList<>();
         int start = he.tail.getIndex();
         loop.add (vmap.get (start));
         cuts.add (isCutEdge (he));
         while (he.head.getIndex() != start) {
            he = outgoing.remove (he.head.getIndex());
            if (he == null) {
               return null; // open boundary
            }
            loop.add (vmap.get (he.tail.getIndex()));
            cuts.add (isCutEdge (he));
         }
         int[] array = new int[loop.size()];
         boolean[] isCut = new boolean[loop.size()];
         for (int k=0; k<array.length; k++) {
            array[k] = loop.get(k);
            isCut[k] = cuts.get(k);
         }
         patchLoops.add (array);
         cutEdges.add (isCut);
      }

      // if the patch overlaps itself in projection, it must be divided
      double areaTol = 1e-14*myLength*myLength;
      for (int[] tri : top.tris) {
         if (area2d (top.pnts.get(tri[0]), top.pnts.get(tri[1]),
                     top.pnts.get(tri[2])) <= areaTol) {
            return null;
         }
      }
      if (loopsIntersect (top.pnts, patchLoops)) {
         return null;
      }
      // notches narrower than the clearance, which is applied later to the
      // union, are filled
      double notchWidth = (myNotchWidth >= 0 ? myNotchWidth : myClearance);
      myNumNotchFills += fillNotches (
         top, top.pnts, patchLoops, cutEdges, notchWidth, areaTol);
      top.loops.addAll (patchLoops);
      return top;
   }

   /**
    * Queries whether a boundary half-edge of a patch is a cut edge, meaning
    * that the face on its other side is either a leading face belonging to
    * another patch, or a pruned leading face.
    */
   private boolean isCutEdge (HalfEdge he) {
      if (he.opposite == null) {
         return false;
      }
      int fi = faceIndex (he.opposite.getFace());
      return fi != -1 && (myLeading[fi] || myPruned[fi]);
   }

   /**
    * Fills narrow notches in the boundary loops of a top surface. A notch is a reflex loop vertex b, with neighbors a and c,
    * whose adjacent edges are not cut edges, and at which the loop turns by
    * at least {@link #MIN_NOTCH_TURN}, so that smooth concave boundaries
    * (which would otherwise be eroded into a coarser polygon, producing
    * ledges in the recess) are left alone. It is filled by adding the ear
    * triangle (a, c, b) to the surface and removing b from the loop, if
    * every point of the ear lies within distance {@code width} of the
    * original loop. By default, {@code width} is the clearance, so that the
    * ear would be covered by the offset of the union anyway. Since
    * filling can be repeated, an upper bound on each loop edge's distance
    * from the original loop is maintained: the new edge (a, c) is within
    * the ear's width of the edges (a, b) and (b, c), which are within their
    * own bounds of the original loop. Without this, repeated filling could
    * erode a smooth concave loop, such as the boundary of a hole, into
    * chords lying well beyond {@code width} from it. Such notches arise where the silhouette of B
    * zigzags across rows of faces that alternately face toward and away
    * from u. Filling them only adds to the solid, and it removes sharp
    * boundary turns that would otherwise produce inverted triangles and
    * thin wall fins. Ear heights are interpolated from the loop vertices.
    *
    * @return number of notches filled
    */
   private static int fillNotches (
      TopSurface top, ArrayList<Point3d> pnts, ArrayList<int[]> loops,
      ArrayList<boolean[]> cuts, double width, double areaTol) {

      int nfills = 0;
      for (int li=0; li<loops.size(); li++) {
         // dev[k] bounds the distance of the edge from loop[k] to loop[k+1]
         // from the original loop
         double[] dev = new double[loops.get(li).length];
         boolean filled = true;
         while (filled && loops.get(li).length > 3) {
            filled = false;
            int[] loop = loops.get(li);
            boolean[] cut = cuts.get(li);
            int n = loop.length;
            for (int i=0; i<n && !filled; i++) {
               int ip = (i+n-1)%n;
               int in = (i+1)%n;
               // cut[k] refers to the edge from loop[k] to loop[k+1]
               if (cut[ip] || cut[i]) {
                  continue;
               }
               Point3d a = pnts.get(loop[ip]);
               Point3d b = pnts.get(loop[i]);
               Point3d c = pnts.get(loop[in]);
               // the patch is to the left, so a notch is a right turn
               if (orient (a.x, a.y, b.x, b.y, c.x, c.y) >= 0 ||
                   area2d (a, c, b) <= areaTol) {
                  continue;
               }
               if (turnAngle (a, b, c) < MIN_NOTCH_TURN) {
                  continue;
               }
               double newDev =
                  notchWidth (a, b, c) + Math.max (dev[ip], dev[i]);
               if (newDev > width) {
                  continue;
               }
               // the loop is simple, so it suffices to check that no other
               // loop vertex lies inside the ear
               boolean empty = true;
               for (int j : loop) {
                  if (j != loop[ip] && j != loop[i] && j != loop[in] &&
                      pointInTriangle (pnts.get(j), a, c, b)) {
                     empty = false;
                     break;
                  }
               }
               if (!empty) {
                  continue;
               }
               top.tris.add (new int[] { loop[ip], loop[in], loop[i] });
               int[] newLoop = new int[n-1];
               boolean[] newCut = new boolean[n-1];
               double[] newDevs = new double[n-1];
               int k = 0;
               for (int j=0; j<n; j++) {
                  if (j != i) {
                     newLoop[k] = loop[j];
                     newCut[k] = (j == ip ? false : cut[j]);
                     newDevs[k] = (j == ip ? newDev : dev[j]);
                     k++;
                  }
               }
               loops.set (li, newLoop);
               cuts.set (li, newCut);
               dev = newDevs;
               nfills++;
               filled = true;
            }
         }
      }
      return nfills;
   }

   /**
    * For an ear (a, b, c), returns the maximum, over the ear, of the
    * distance to the nearer of the edges (a, b) and (b, c), computed in the
    * xy plane. The maximum lies on the chord (a, c), at its intersection
    * with the bisector of the angle at b.
    */
   /**
    * Returns the magnitude of the turn, in radians, from the direction of
    * edge (a, b) to that of edge (b, c), computed in the xy plane.
    */
   private static double turnAngle (Point3d a, Point3d b, Point3d c) {
      double ux = b.x-a.x, uy = b.y-a.y;
      double vx = c.x-b.x, vy = c.y-b.y;
      return Math.abs (Math.atan2 (ux*vy-uy*vx, ux*vx+uy*vy));
   }

   private static double notchWidth (Point3d a, Point3d b, Point3d c) {
      double ux = a.x-b.x, uy = a.y-b.y;
      double vx = c.x-b.x, vy = c.y-b.y;
      double lu = Math.hypot (ux, uy);
      double lv = Math.hypot (vx, vy);
      if (lu == 0 || lv == 0) {
         return 0;
      }
      // the bisector meets the chord where it divides it in the ratio lu:lv
      double s = lu/(lu+lv);
      double mx = a.x + s*(c.x-a.x);
      double my = a.y + s*(c.y-a.y);
      return Math.min (segmentDistance (mx, my, b, a),
                       segmentDistance (mx, my, b, c));
   }

   /**
    * Returns the xy distance from (x, y) to the segment (p0, p1).
    */
   private static double segmentDistance (
      double x, double y, Point3d p0, Point3d p1) {
      double dx = p1.x-p0.x, dy = p1.y-p0.y;
      double len2 = dx*dx + dy*dy;
      double t = (len2 == 0 ? 0 : ((x-p0.x)*dx + (y-p0.y)*dy)/len2);
      t = Math.max (0, Math.min (1, t));
      return Math.hypot (x-(p0.x+t*dx), y-(p0.y+t*dy));
   }

   /**
    * Locates points within a set of triangles that project one-to-one onto
    * the xy plane, using a uniform grid, and returns the interpolated
    * height there.
    */
   private static class TriangleLocator {
      ArrayList<Point3d> pnts;
      ArrayList<int[]> tris;
      HashMap<Long,ArrayList<Integer>> grid = new HashMap<>();
      double h;

      TriangleLocator (ArrayList<Point3d> pnts, ArrayList<int[]> tris, double h) {
         this.pnts = pnts;
         this.tris = tris;
         this.h = (h > 0 ? h : 1);
         for (int ti=0; ti<tris.size(); ti++) {
            int[] tri = tris.get(ti);
            double xmin = Double.POSITIVE_INFINITY;
            double ymin = Double.POSITIVE_INFINITY;
            double xmax = Double.NEGATIVE_INFINITY;
            double ymax = Double.NEGATIVE_INFINITY;
            for (int vi : tri) {
               Point3d q = pnts.get(vi);
               xmin = Math.min (xmin, q.x); xmax = Math.max (xmax, q.x);
               ymin = Math.min (ymin, q.y); ymax = Math.max (ymax, q.y);
            }
            long ix0 = (long)Math.floor (xmin/this.h);
            long ix1 = (long)Math.floor (xmax/this.h);
            long iy0 = (long)Math.floor (ymin/this.h);
            long iy1 = (long)Math.floor (ymax/this.h);
            for (long ix=ix0; ix<=ix1; ix++) {
               for (long iy=iy0; iy<=iy1; iy++) {
                  grid.computeIfAbsent (
                     cellKey (ix, iy), k -> new ArrayList<>()).add (ti);
               }
            }
         }
      }

      /**
       * Returns the indices of the triangles whose grid cells overlap the
       * given 2D bounding box.
       */
      HashSet<Integer> candidates (
         double xmin, double ymin, double xmax, double ymax) {
         HashSet<Integer> set = new HashSet<>();
         long ix0 = (long)Math.floor (xmin/h);
         long ix1 = (long)Math.floor (xmax/h);
         long iy0 = (long)Math.floor (ymin/h);
         long iy1 = (long)Math.floor (ymax/h);
         for (long ix=ix0; ix<=ix1; ix++) {
            for (long iy=iy0; iy<=iy1; iy++) {
               ArrayList<Integer> cell = grid.get (cellKey (ix, iy));
               if (cell != null) {
                  set.addAll (cell);
               }
            }
         }
         return set;
      }

      /**
       * Returns the height of the triangles at (x,y), or negative infinity
       * if (x,y) lies outside them.
       */
      double height (double x, double y) {
         ArrayList<Integer> cell = grid.get (
            cellKey ((long)Math.floor (x/h), (long)Math.floor (y/h)));
         if (cell != null) {
            for (int ti : cell) {
               int[] tri = tris.get(ti);
               Point3d a = pnts.get(tri[0]);
               Point3d b = pnts.get(tri[1]);
               Point3d c = pnts.get(tri[2]);
               double area = orient (a.x, a.y, b.x, b.y, c.x, c.y);
               if (area <= 0) {
                  continue;
               }
               double sa = orient (b.x, b.y, c.x, c.y, x, y)/area;
               double sb = orient (c.x, c.y, a.x, a.y, x, y)/area;
               double sc = 1 - sa - sb;
               if (sa >= 0 && sb >= 0 && sc >= 0) {
                  return sa*a.z + sb*b.z + sc*c.z;
               }
            }
         }
         return Double.NEGATIVE_INFINITY;
      }
   }

   private static double meanEdgeLength (
      ArrayList<Point3d> pnts, ArrayList<int[]> tris) {
      double sum = 0;
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            Point3d a = pnts.get(tri[k]);
            Point3d b = pnts.get(tri[(k+1)%3]);
            sum += Math.hypot (b.x-a.x, b.y-a.y);
         }
      }
      return tris.size() > 0 ? sum/(3*tris.size()) : 0;
   }

   private static boolean pointInTriangle (
      Point3d p, Point3d a, Point3d b, Point3d c) {
      return (orient (a.x, a.y, b.x, b.y, p.x, p.y) >= 0 &&
              orient (b.x, b.y, c.x, c.y, p.x, p.y) >= 0 &&
              orient (c.x, c.y, a.x, a.y, p.x, p.y) >= 0);
   }

   private static double orient (
      double ax, double ay, double bx, double by, double cx, double cy) {
      return (bx-ax)*(cy-ay) - (by-ay)*(cx-ax);
   }

   private static double area2d (Point3d a, Point3d b, Point3d c) {
      return 0.5*orient (a.x, a.y, b.x, b.y, c.x, c.y);
   }

   /**
    * Tests whether two segments intersect in the xy plane, including
    * touching and collinear overlap.
    */
   private static boolean segmentsIntersect (
      Point3d a, Point3d b, Point3d c, Point3d d) {
      double o1 = orient (a.x, a.y, b.x, b.y, c.x, c.y);
      double o2 = orient (a.x, a.y, b.x, b.y, d.x, d.y);
      double o3 = orient (c.x, c.y, d.x, d.y, a.x, a.y);
      double o4 = orient (c.x, c.y, d.x, d.y, b.x, b.y);
      if (o1 == 0 && o2 == 0) {
         // collinear: check for overlap along the dominant axis
         if (Math.abs (b.x-a.x) >= Math.abs (b.y-a.y)) {
            return (Math.max (c.x, d.x) >= Math.min (a.x, b.x) &&
                    Math.min (c.x, d.x) <= Math.max (a.x, b.x));
         }
         else {
            return (Math.max (c.y, d.y) >= Math.min (a.y, b.y) &&
                    Math.min (c.y, d.y) <= Math.max (a.y, b.y));
         }
      }
      return (o1*o2 <= 0 && o3*o4 <= 0);
   }
}
