/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.util.*;
import java.io.File;
import java.io.IOException;

import maspack.matrix.*;
import maspack.geometry.*;
import maspack.util.*;
import maspack.render.RenderableUtils;
import maspack.collision.SurfaceMeshIntersector.RegionType;

/**
 * Computes constructive solid geometry (CSG) operations (union,
 * intersection and subtraction) on triangular polygonal meshes.
 *
 * <p>The builder maintains a <i>current mesh</i>, which is the left operand
 * of incremental operations. It is set by the {@link
 * #CSGBuilder(PolygonalMesh)} constructor, by {@link #setMesh}, or as the
 * result of {@link #compute}, {@link #union}, {@link #intersect} or {@link
 * #subtract}, each of which also starts a new <i>chain</i> of steps. Each
 * call to {@link #apply apply()} then combines the current mesh with a
 * tool mesh (optionally at a given pose, or swept along a sequence of
 * poses) and makes the result the current mesh, which is obtained with
 * {@link #getMesh}. {@link #clip} returns the part of a surface inside or
 * outside a solid and does not change the current mesh.
 *
 * <p>Input meshes are read in world coordinates (using their mesh-to-world
 * transforms) and are not modified, except that a tool's mesh-to-world
 * transform is changed temporarily while it is applied at a given pose.
 * Results are in world coordinates, with an identity mesh-to-world
 * transform. If both inputs of an operation are closed, its result is
 * closed and manifold (as checked by {@link PolygonalMesh#isClosed}) unless
 * the operation's status is {@link CSGStats.Status#FAILED}; it may still
 * contain coincident vertices, slivers or self-intersections. Open inputs
 * are supported (see below).
 *
 * <p>Each primitive operation (one pair of meshes) records a {@link
 * CSGStats} with its status and diagnostics; the stats of the steps of the
 * current chain are available from {@link #getStats}. The failure policy
 * ({@link #setFailurePolicy}) determines what happens when an operation
 * fails. Results are reconditioned by default (see {@link
 * #setReconditionTol}) to remove ill-conditioned triangles.
 *
 * <p>A builder is not thread-safe.
 *
 * <h2>Algorithm</h2>
 *
 * The engine is based on integer winding levels and local start/end
 * pairing, with all geometric decisions made by exact, symbolically
 * perturbed predicates. Outline (for meshes M0 and M1; "the other mesh" of
 * M is N):
 *
 * <ol>
 * <li><b>Mips:</b> every intersection of an edge of one mesh with a face of
 * the other (a "mip") is found by the exact, symbolically perturbed
 * segment-triangle predicate. Each mip gets one output vertex, shared by
 * both meshes, and a crossing sign sigma = +1 if the edge's (canonical)
 * tail is in front of the face and its head behind it, -1 otherwise.
 *
 * <li><b>Segments:</b> mips are grouped by face pair (f of M0, g of M1); an
 * edge mip belongs to the pairs of both faces adjacent to its edge. Each
 * intersecting face pair has exactly two mips, which bound one "seam"
 * segment. Segments sharing mips form contours, which are used only to
 * classify contours of open meshes.
 *
 * <li><b>Levels:</b> each vertex v of M gets an integer level w(v): the
 * winding number of N about v. Along an edge, w rises by sigma at each mip,
 * which gives the relative levels within a connected component by weighted
 * union-find; one ray test per component anchors them.
 *
 * <li><b>Inclusion:</b> the number of output copies of each part of M is
 * I = c + kappa*w, with (c,kappa) = (1,-1) for OUTSIDE, (0,1) for INSIDE,
 * and (0,-1) for INSIDE flipped (the subtracted mesh of a difference);
 * I &lt; 0 means reversed. kappa is the same for both meshes in every
 * operation, which makes seam half-edges of the two meshes opposite.
 *
 * <li><b>Edge pieces:</b> the retained pieces of each edge are formed by
 * collecting "start" and "end" events along it (at its end vertices and at
 * its mips, as I changes) and joining the i-th start to the i-th end. Only
 * the counts must agree, so coincident or misordered mips cost geometry
 * only.
 *
 * <li><b>Seam half-edges:</b> each segment is directed in its face of each
 * mesh from the sign kappa*sigma of either of its mips, so that the kept
 * part of the face is on its left.
 *
 * <li><b>Assembly:</b> the piece and seam half-edges of each face are linked
 * into loops, classified as outer loops or holes by signed area, and
 * triangulated; faces with no cuts are copied |I| times.
 *
 * <li><b>Cleanup</b> as for the old pipeline, using a {@link
 * ManifoldMeshBuilder}, with pinched vertices split.
 * </ol>
 *
 * <p>Open meshes: a contour is used for mesh M only if it divides M, that
 * is, if it does not end at an open edge of N crossing a face of M. Levels
 * with respect to an open N are relative; each component's minimum level
 * (including the inside of floating loops) is set to 0, or, for ill-posed
 * input whose levels span more than 0 and 1, the levels are anchored to
 * put the most vertices at 0 or 1. Floating loops of zero area are
 * ignored. Components with no dividing contour are omitted if there are
 * any intersections, and are otherwise outside.
 */
public class CSGBuilder {

   /** Level of vertices in components left out of the output. */
   static final int OMIT = Integer.MIN_VALUE;

   // ------------------------------------------------------------------
   // Public API
   // ------------------------------------------------------------------

   /**
    * CSG operations. For {@link #SUBTRACT}, the right operand is
    * subtracted from the left one.
    */
   public enum CSGOp {
      UNION,
      INTERSECT,
      SUBTRACT
   };

   /**
    * Determines what happens when an operation fails (status {@link
    * CSGStats.Status#FAILED}).
    */
   public enum FailurePolicy {
      /**
       * Throw a {@link CSGException}.
       */
      THROW,

      /**
       * Use the operation's left operand as its result. For {@link
       * CSGBuilder#clip clip()}, this is the same as {@link #ACCEPT}.
       */
      KEEP_PREVIOUS,

      /**
       * Use the result anyway. If the engine threw an exception, so that
       * there is no result, a {@link CSGException} is thrown.
       */
      ACCEPT
   };

   /**
    * Determines how {@link CSGBuilder#subtract subtract(A,B...)} (and
    * {@link CSGBuilder#compute compute()} with {@link CSGOp#SUBTRACT})
    * proceeds when there is more than one mesh to subtract.
    */
   public enum SubtractStrategy {
      /**
       * Subtract the meshes one at a time.
       */
      SEQUENTIAL,

      /**
       * Form the union of the meshes to be subtracted, and subtract it
       * in one operation.
       */
      UNION_FIRST
   };

   public static final double DEFAULT_RECONDITION_TOL = 1e-7;
   public static final double DEFAULT_LENGTH_SCALE = 0;
   public static final BVTree.Type DEFAULT_BV_TREE_TYPE = BVTree.Type.AABB;
   public static final FailurePolicy DEFAULT_FAILURE_POLICY =
      FailurePolicy.ACCEPT;
   public static final SubtractStrategy DEFAULT_SUBTRACT_STRATEGY =
      SubtractStrategy.SEQUENTIAL;

   /** Relative tolerance for quality checks. */
   static final double QUALITY_TOL = 1e-7;

   /** Relative position tolerance. */
   private static final double DOUBLE_PREC = 2.0e-13;

   // if false, slivers left by triangulation are not removed by edge flips
   static boolean csgFlip =
      !System.getProperty ("csg.flip", "true").equals ("false");

   // factor (times the position tolerance) for the round-off cleanup
   // applied to CSG results when reconditioning is off; 0 disables it
   static double csgEpsilonFactor =
      Double.parseDouble (System.getProperty ("csg.eps", "0"));

   // factor (times the position tolerance) for welding the endpoints of
   // short triangle edges in CSG results when reconditioning is on; 0
   // disables it
   static double csgWeldFactor =
      Double.parseDouble (System.getProperty ("csg.weld", "1e4"));

   // if true, removes redundant contour vertices (on a straight crease or
   // in a planar region) from CSG results when reconditioning is on
   static boolean csgSimplify =
      !System.getProperty ("csg.simplify", "true").equals ("false");

   // if true, pairs of oppositely oriented triangles with the same vertices,
   // created by welding (zero-thickness sheets), are removed
   static boolean csgWeldCancel =
      !System.getProperty ("csg.weldCancel", "true").equals ("false");

   /**
    * Creates the builder for the output mesh of a CSG operation, with the
    * settings given by the csg system properties.
    *
    * @param posTol absolute position tolerance
    * @param relReconTol relative recondition tolerance ({@code <= 0}
    * disables reconditioning)
    * @param reconTol absolute recondition tolerance
    */
   static ManifoldMeshBuilder createMeshBuilder (
      double posTol, double relReconTol, double reconTol) {
      ManifoldMeshBuilder builder = new ManifoldMeshBuilder();
      builder.setPositionTol (posTol);
      builder.setReconditionTol (relReconTol > 0 ? reconTol : 0);
      builder.setEpsilonFactor (csgEpsilonFactor);
      builder.setWeldFactor (csgWeldFactor);
      builder.setSimplifyMarkedVertices (csgSimplify);
      builder.setWeldCancel (csgWeldCancel);
      builder.setCancelSheets (SurfaceMeshIntersector.csgCancelSheets);
      return builder;
   }

   private double myReconditionTol = DEFAULT_RECONDITION_TOL;
   private double myLengthScale = DEFAULT_LENGTH_SCALE;
   private BVTree.Type myBVTreeType = DEFAULT_BV_TREE_TYPE;
   private FailurePolicy myFailurePolicy = DEFAULT_FAILURE_POLICY;
   private SubtractStrategy mySubtractStrategy = DEFAULT_SUBTRACT_STRATEGY;
   private boolean myCheckInvariants = false;
   private boolean myCheckQuality = false;
   private boolean myWriteErrorFiles = false;
   private File myErrorFileDir = null; // null: current directory
   private int myErrorFileCnt = 0;

   private PolygonalMesh myCurrent;   // current mesh: left operand of apply
   private double myChainScale;       // reference length; 0 = not yet set
   private ArrayList<CSGStats> myStepStats = new ArrayList<>();
   private CSGStats myLastStats;

   /**
    * Creates a builder with no current mesh.
    */
   public CSGBuilder() {
   }

   /**
    * Creates a builder with an initial current mesh. Equivalent to {@link
    * #CSGBuilder()} followed by {@link #setMesh setMesh(mesh)}.
    *
    * @param mesh initial current mesh
    */
   public CSGBuilder (PolygonalMesh mesh) {
      setMesh (mesh);
   }

   // attributes

   /**
    * Queries the relative reconditioning tolerance. See {@link
    * #setReconditionTol}.
    *
    * @return relative reconditioning tolerance
    */
   public double getReconditionTol() {
      return myReconditionTol;
   }

   /**
    * Sets the relative tolerance used to recondition results: triangles
    * with features (such as altitudes) below this tolerance times the
    * length scale are removed by edge collapses and flips, and coincident
    * opposite-facing triangles are cancelled. The default is {@code 1e-7};
    * 0 disables reconditioning, which leaves the exact result of the
    * engine, valid but typically with many ill-conditioned triangles.
    *
    * @param tol relative reconditioning tolerance
    */
   public void setReconditionTol (double tol) {
      myReconditionTol = Math.max (0, tol);
   }

   /**
    * Queries the length scale. See {@link #setLengthScale}.
    *
    * @return length scale, or 0 if determined automatically
    */
   public double getLengthScale() {
      return myLengthScale;
   }

   /**
    * Sets the reference length that multiplies the relative reconditioning
    * and quality tolerances. If 0 (the default), it is set at the start of
    * each chain from the radii of the inputs to its first step (for {@link
    * #compute}, all its inputs), and then kept for the rest of the chain,
    * so that the tolerances do not drift as the current mesh changes.
    *
    * @param len length scale, or 0 to determine it automatically
    */
   public void setLengthScale (double len) {
      myLengthScale = Math.max (0, len);
   }

   /**
    * Queries the bounding volume tree type. See {@link #setBVTreeType}.
    *
    * @return bounding volume tree type
    */
   public BVTree.Type getBVTreeType() {
      return myBVTreeType;
   }

   /**
    * Sets the type of bounding volume tree used to find the intersections
    * between meshes. If a mesh's own tree (returned by {@link
    * MeshBase#getBVTree}) is of this type, it is used; otherwise a
    * temporary tree is created for each operation (once per sweep, for
    * {@link #apply(CSGOp,PolygonalMesh,List)}). {@link
    * BVTree.Type#DEFAULT} causes each mesh's own tree to be used. The
    * default is {@link BVTree.Type#AABB}, which is much faster to build
    * than an OBB tree.
    *
    * @param type bounding volume tree type
    */
   public void setBVTreeType (BVTree.Type type) {
      myBVTreeType = (type == null ? BVTree.Type.DEFAULT : type);
   }

   /**
    * Queries the failure policy. See {@link #setFailurePolicy}.
    *
    * @return failure policy
    */
   public FailurePolicy getFailurePolicy() {
      return myFailurePolicy;
   }

   /**
    * Sets what happens when an operation fails. The default is {@link
    * FailurePolicy#ACCEPT}.
    *
    * @param policy failure policy
    */
   public void setFailurePolicy (FailurePolicy policy) {
      myFailurePolicy = policy;
   }

   /**
    * Queries the subtract strategy. See {@link #setSubtractStrategy}.
    *
    * @return subtract strategy
    */
   public SubtractStrategy getSubtractStrategy() {
      return mySubtractStrategy;
   }

   /**
    * Sets how several meshes are subtracted in one call. The default is
    * {@link SubtractStrategy#SEQUENTIAL}.
    *
    * @param strategy subtract strategy
    */
   public void setSubtractStrategy (SubtractStrategy strategy) {
      mySubtractStrategy = strategy;
   }

   /**
    * Queries whether extra invariant checks are enabled. See {@link
    * #setCheckInvariants}.
    *
    * @return {@code true} if extra invariant checks are enabled
    */
   public boolean getCheckInvariants() {
      return myCheckInvariants;
   }

   /**
    * Enables extra invariant checks, which cost additional time. Failed
    * checks are counted in {@link CSGStats#numInvariantErrors}. The
    * default is {@code false}.
    *
    * @param enable if {@code true}, enables extra invariant checks
    */
   public void setCheckInvariants (boolean enable) {
      myCheckInvariants = enable;
   }

   /**
    * Queries whether quality checking is enabled. See {@link
    * #setCheckQuality}.
    *
    * @return {@code true} if quality checking is enabled
    */
   public boolean getCheckQuality() {
      return myCheckQuality;
   }

   /**
    * Enables quality checking, which sets {@link CSGStats#numBadTriangles}
    * and {@link CSGStats#numSheetTriangles} for each operation, using a
    * tolerance of {@code 1e-7} times the length scale. This costs a
    * spatial search over each result. The default is {@code false}.
    *
    * @param enable if {@code true}, enables quality checking
    */
   public void setCheckQuality (boolean enable) {
      myCheckQuality = enable;
   }

   /**
    * Queries whether error files are written. See {@link
    * #setWriteErrorFiles}.
    *
    * @return {@code true} if error files are written
    */
   public boolean getWriteErrorFiles() {
      return myWriteErrorFiles;
   }

   /**
    * Enables writing the two input meshes of a failed operation, in world
    * coordinates, as .obj files in the error file directory. The default
    * is {@code false}.
    *
    * @param enable if {@code true}, enables error files
    */
   public void setWriteErrorFiles (boolean enable) {
      myWriteErrorFiles = enable;
   }

   /**
    * Queries the error file directory. See {@link #setErrorFileDir}.
    *
    * @return error file directory, or {@code null} for the current
    * directory
    */
   public File getErrorFileDir() {
      return myErrorFileDir;
   }

   /**
    * Sets the directory for error files. {@code null} (the default)
    * denotes the current directory.
    *
    * @param dir error file directory
    */
   public void setErrorFileDir (File dir) {
      myErrorFileDir = dir;
   }

   // current mesh

   /**
    * Sets the current mesh to a copy of {@code mesh}, so that later changes
    * to {@code mesh} do not affect the builder, and starts a new chain.
    * {@code null} clears the current mesh.
    *
    * @param mesh new current mesh
    */
   public void setMesh (PolygonalMesh mesh) {
      if (mesh == null) {
         clearMesh();
         return;
      }
      checkMesh (mesh);
      startChain (0);
      myCurrent = new PolygonalMesh (mesh);
   }

   /**
    * Returns the current mesh, or {@code null} if there is none. The mesh
    * is not copied: it remains the left operand of the next {@code apply},
    * which sees any changes made to it before then (it should remain
    * triangular and, for closed results, closed). Operations do not
    * modify it, and once another operation has produced a new current
    * mesh, the builder no longer uses it.
    *
    * @return current mesh, or {@code null}
    */
   public PolygonalMesh getMesh() {
      return myCurrent;
   }

   /**
    * Clears the current mesh and the chain.
    */
   public void clearMesh() {
      myCurrent = null;
      myStepStats.clear();
      myChainScale = 0;
   }

   // operations

   /**
    * Combines meshes with a single operation, makes the result the
    * current mesh, and starts a new chain. For {@link CSGOp#UNION} and
    * {@link CSGOp#INTERSECT}, the meshes are combined pairwise in a
    * balanced tree; for {@link CSGOp#SUBTRACT}, the meshes {@code B} are
    * subtracted from {@code A}, as determined by the subtract strategy. If
    * {@code B} is empty, the result is a copy of {@code A}.
    *
    * @param op operation
    * @param A first mesh (the mesh subtracted from, for SUBTRACT)
    * @param B other meshes
    * @return result, as returned by {@link #getMesh}
    */
   public PolygonalMesh compute (
      CSGOp op, PolygonalMesh A, PolygonalMesh... B) {
      if (op == null) {
         throw new IllegalArgumentException ("op is null");
      }
      checkMesh (A);
      double scale = RenderableUtils.getRadius (A);
      for (PolygonalMesh b : B) {
         checkMesh (b);
         scale = Math.max (scale, RenderableUtils.getRadius (b));
      }
      startChain (scale);
      myCurrent = null;
      PolygonalMesh res;
      if (B.length == 0) {
         res = A;
      }
      else if (op == CSGOp.SUBTRACT) {
         if (mySubtractStrategy == SubtractStrategy.UNION_FIRST &&
             B.length > 1) {
            PolygonalMesh U = reduce (CSGOp.UNION, Arrays.asList (B));
            res = step (op, A, U, null);
         }
         else {
            res = A;
            for (PolygonalMesh b : B) {
               res = step (op, res, b, null);
            }
         }
      }
      else {
         ArrayList<PolygonalMesh> list = new ArrayList<>();
         list.add (A);
         list.addAll (Arrays.asList (B));
         res = reduce (op, list);
      }
      // with KEEP_PREVIOUS, or no B, the result may be an input
      boolean isInput = (res == A);
      for (PolygonalMesh b : B) {
         isInput |= (res == b);
      }
      myCurrent = isInput ? new PolygonalMesh (res) : res;
      return getMesh();
   }

   /**
    * Computes the union of meshes; equivalent to {@link #compute
    * compute(CSGOp.UNION,A,B)}.
    *
    * @param A first mesh
    * @param B other meshes
    * @return result, as returned by {@link #getMesh}
    */
   public PolygonalMesh union (PolygonalMesh A, PolygonalMesh... B) {
      return compute (CSGOp.UNION, A, B);
   }

   /**
    * Computes the intersection of meshes; equivalent to {@link #compute
    * compute(CSGOp.INTERSECT,A,B)}.
    *
    * @param A first mesh
    * @param B other meshes
    * @return result, as returned by {@link #getMesh}
    */
   public PolygonalMesh intersect (PolygonalMesh A, PolygonalMesh... B) {
      return compute (CSGOp.INTERSECT, A, B);
   }

   /**
    * Subtracts meshes from {@code A}; equivalent to {@link #compute
    * compute(CSGOp.SUBTRACT,A,B)}.
    *
    * @param A mesh to subtract from
    * @param B meshes to subtract
    * @return result, as returned by {@link #getMesh}
    */
   public PolygonalMesh subtract (PolygonalMesh A, PolygonalMesh... B) {
      return compute (CSGOp.SUBTRACT, A, B);
   }

   /**
    * Combines the current mesh (the left operand) with {@code tool} and
    * makes the result the current mesh.
    *
    * @param op operation
    * @param tool right operand
    * @throws IllegalStateException if there is no current mesh
    */
   public void apply (CSGOp op, PolygonalMesh tool) {
      checkApply (op, tool);
      applyStep (op, tool, null);
   }

   /**
    * Combines the current mesh with {@code tool} placed at the pose {@code
    * TTW} (which replaces its mesh-to-world transform during the
    * operation), and makes the result the current mesh.
    *
    * @param op operation
    * @param tool right operand
    * @param TTW pose of the tool in world coordinates
    * @throws IllegalStateException if there is no current mesh
    */
   public void apply (CSGOp op, PolygonalMesh tool, RigidTransform3d TTW) {
      checkApply (op, tool);
      RigidTransform3d save = new RigidTransform3d (tool.getMeshToWorld());
      try {
         tool.setMeshToWorld (TTW);
         applyStep (op, tool, null);
      }
      finally {
         tool.setMeshToWorld (save);
      }
   }

   /**
    * Combines the current mesh with {@code tool} at each pose of {@code
    * sweep} in turn, as successive steps, and makes the final result the
    * current mesh. Any temporary bounding volume tree for the tool is
    * built only once.
    *
    * @param op operation
    * @param tool right operand
    * @param sweep poses of the tool in world coordinates
    * @throws IllegalStateException if there is no current mesh
    */
   public void apply (
      CSGOp op, PolygonalMesh tool, List<RigidTransform3d> sweep) {
      checkApply (op, tool);
      RigidTransform3d save = new RigidTransform3d (tool.getMeshToWorld());
      try {
         BVTree tree = null;
         for (RigidTransform3d TTW : sweep) {
            tool.setMeshToWorld (TTW);
            if (tree == null) {
               tree = getTree (tool);
            }
            tree.setBvhToWorld (TTW);
            applyStep (op, tool, tree);
         }
      }
      finally {
         tool.setMeshToWorld (save);
      }
   }

   /**
    * Returns the part of {@code surface} that is inside (or outside) the
    * solid bounded by {@code solid}. The result is generally open. The
    * current mesh and the chain are not changed; the operation's stats are
    * available from {@link #getLastStats}.
    *
    * @param surface surface to clip
    * @param solid mesh bounding the clipping solid
    * @param keepInside if {@code true}, keep the part inside {@code solid};
    * otherwise keep the part outside it
    * @return clipped surface
    */
   public PolygonalMesh clip (
      PolygonalMesh surface, PolygonalMesh solid, boolean keepInside) {
      checkMesh (surface);
      checkMesh (solid);
      return doOp (
         surface, keepInside ? RegionType.INSIDE : RegionType.OUTSIDE,
         solid, RegionType.NONE, null, /*chain=*/false, myLengthScale);
   }

   // stats

   /**
    * Returns the number of steps in the current chain.
    *
    * @return number of steps
    */
   public int numSteps() {
      return myStepStats.size();
   }

   /**
    * Returns the stats of step {@code k} of the current chain.
    *
    * @param k step index
    * @return stats of step {@code k}
    */
   public CSGStats getStats (int k) {
      return myStepStats.get (k);
   }

   /**
    * Returns the stats of the most recent primitive operation, including
    * {@link #clip}, or {@code null} if there is none.
    *
    * @return stats of the most recent operation
    */
   public CSGStats getLastStats() {
      return myLastStats;
   }

   /**
    * Returns the most severe status of the steps of the current chain, or
    * {@link CSGStats.Status#OK} if there are no steps.
    *
    * @return worst status of the current chain
    */
   public CSGStats.Status getStatus() {
      CSGStats.Status status = CSGStats.Status.OK;
      for (CSGStats s : myStepStats) {
         status = status.worst (s.status);
      }
      return status;
   }

   // implementation

   private void checkMesh (PolygonalMesh mesh) {
      if (mesh == null) {
         throw new IllegalArgumentException ("mesh is null");
      }
      if (!mesh.isTriangular()) {
         throw new IllegalArgumentException ("mesh is not triangular");
      }
   }

   private void checkApply (CSGOp op, PolygonalMesh tool) {
      if (op == null) {
         throw new IllegalArgumentException ("op is null");
      }
      checkMesh (tool);
      if (myCurrent == null) {
         throw new IllegalStateException ("no current mesh");
      }
   }

   private void startChain (double scale) {
      myStepStats.clear();
      myChainScale = (myLengthScale > 0 ? myLengthScale : scale);
   }

   private BVTree getTree (PolygonalMesh mesh) {
      BVTree.Type type = myBVTreeType;
      if (type == BVTree.Type.DEFAULT ||
          mesh.getEffectiveBVTreeType() == type) {
         return mesh.getBVTree();
      }
      else {
         return mesh.createBVTree (type);
      }
   }

   // subset trees: for an AABB mesh with at least this many faces, the
   // tree is built over only the faces that can meet the other mesh
   static int SUBSET_TREE_MIN_FACES = 2000;
   static boolean useSubsetTrees =
      !System.getProperty ("csg.subsetTrees", "true").equals ("false");

   /**
    * Returns a tree for finding the faces of mesh that intersect other.
    * For a large AABB mesh with no cached AABB tree, the tree contains
    * only the faces whose bounds meet the bounds of other (expanded
    * slightly), unless they are more than half of the faces; faces outside
    * these bounds cannot intersect other. Unlike the full tree, such a tree
    * is not cached in the mesh. A cached AABB tree is used even if it is
    * out of date, since updating it is about as cheap as building a subset
    * tree, and leaves the mesh with an up-to-date tree.
    */
   private BVTree getTree (PolygonalMesh mesh, PolygonalMesh other) {
      int nf = mesh.numFaces();
      if (!useSubsetTrees || nf < SUBSET_TREE_MIN_FACES ||
          mesh.resolveBVTreeType (myBVTreeType) != BVTree.Type.AABB ||
          (mesh.hasBVTree() &&
           mesh.getEffectiveBVTreeType() == BVTree.Type.AABB)) {
         // small, non-AABB, or with a cached (possibly stale) AABB tree
         return getTree (mesh);
      }
      // world bounds of other
      double[] wb = new double[] {
         Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
         Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
         Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
      Point3d p = new Point3d();
      RigidTransform3d TOW =
         (other.meshToWorldIsIdentity() ? null : other.getMeshToWorld());
      for (int i=0; i<other.numVertices(); i++) {
         p.set (other.getVertex(i).pnt);
         if (TOW != null) {
            p.transform (TOW);
         }
         wb[0] = Math.min (wb[0], p.x);
         wb[1] = Math.min (wb[1], p.y);
         wb[2] = Math.min (wb[2], p.z);
         wb[3] = Math.max (wb[3], p.x);
         wb[4] = Math.max (wb[4], p.y);
         wb[5] = Math.max (wb[5], p.z);
      }
      if (other.numVertices() == 0) {
         return getTree (mesh);
      }
      // map into mesh coordinates (bounds of the transformed corners),
      // expanded by a small relative amount
      double[] lb = new double[] {
         Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
         Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
         Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
      RigidTransform3d TMW =
         (mesh.meshToWorldIsIdentity() ? null : mesh.getMeshToWorld());
      for (int c=0; c<8; c++) {
         p.set (wb[(c&1)==0 ? 0 : 3], wb[(c&2)==0 ? 1 : 4],
                wb[(c&4)==0 ? 2 : 5]);
         if (TMW != null) {
            p.inverseTransform (TMW);
         }
         lb[0] = Math.min (lb[0], p.x);
         lb[1] = Math.min (lb[1], p.y);
         lb[2] = Math.min (lb[2], p.z);
         lb[3] = Math.max (lb[3], p.x);
         lb[4] = Math.max (lb[4], p.y);
         lb[5] = Math.max (lb[5], p.z);
      }
      double margin = 1e-8*RenderableUtils.getRadius (mesh);
      double tol = 1e-6*Math.sqrt (
         sqr(lb[3]-lb[0]) + sqr(lb[4]-lb[1]) + sqr(lb[5]-lb[2])) + 4*margin;
      for (int k=0; k<3; k++) {
         lb[k] -= tol;
         lb[k+3] += tol;
      }
      Face[] sel = new Face[nf];
      int nsel = 0;
      for (int f=0; f<nf; f++) {
         Face face = mesh.getFace (f);
         HalfEdge he = face.firstHalfEdge();
         Point3d p0 = he.getHead().pnt;
         Point3d p1 = he.getNext().getHead().pnt;
         Point3d p2 = he.getTail().pnt;
         if ((p0.x < lb[0] && p1.x < lb[0] && p2.x < lb[0]) ||
             (p0.x > lb[3] && p1.x > lb[3] && p2.x > lb[3]) ||
             (p0.y < lb[1] && p1.y < lb[1] && p2.y < lb[1]) ||
             (p0.y > lb[4] && p1.y > lb[4] && p2.y > lb[4]) ||
             (p0.z < lb[2] && p1.z < lb[2] && p2.z < lb[2]) ||
             (p0.z > lb[5] && p1.z > lb[5] && p2.z > lb[5])) {
            continue;
         }
         sel[nsel++] = face;
      }
      if (nsel > nf/2) {
         return getTree (mesh);
      }
      if (nsel == 0) {
         // no face can intersect; any face will do
         sel[nsel++] = mesh.getFace (0);
      }
      AABBTree tree = new AABBTree();
      tree.setMaxLeafElements (2);
      tree.setMargin (margin);
      tree.build (sel, nsel);
      tree.numberNodes();
      tree.setBvhToWorld (mesh.getMeshToWorld());
      return tree;
   }

   private static double sqr (double x) {
      return x*x;
   }

   private static RegionType[] opRegions (CSGOp op) {
      switch (op) {
         case UNION: {
            return new RegionType[] { RegionType.OUTSIDE, RegionType.OUTSIDE };
         }
         case INTERSECT: {
            return new RegionType[] { RegionType.INSIDE, RegionType.INSIDE };
         }
         case SUBTRACT: {
            return new RegionType[] { RegionType.OUTSIDE, RegionType.INSIDE };
         }
         default: {
            throw new UnsupportedOperationException (
               "Operation "+op+" not implemented");
         }
      }
   }

   /**
    * Combines a list of meshes pairwise in a balanced tree.
    */
   private PolygonalMesh reduce (CSGOp op, List<PolygonalMesh> meshes) {
      ArrayList<PolygonalMesh> list = new ArrayList<>(meshes);
      while (list.size() > 1) {
         ArrayList<PolygonalMesh> next = new ArrayList<>();
         for (int i=0; i<list.size(); i+=2) {
            if (i+1 < list.size()) {
               next.add (step (op, list.get(i), list.get(i+1), null));
            }
            else {
               next.add (list.get(i));
            }
         }
         list = next;
      }
      return list.get(0);
   }

   private void applyStep (CSGOp op, PolygonalMesh tool, BVTree toolTree) {
      if (myChainScale == 0) {
         myChainScale = Math.max (
            RenderableUtils.getRadius (myCurrent),
            RenderableUtils.getRadius (tool));
      }
      myCurrent = step (op, myCurrent, tool, toolTree);
   }

   private PolygonalMesh step (
      CSGOp op, PolygonalMesh left, PolygonalMesh right, BVTree rightTree) {
      RegionType[] regs = opRegions (op);
      return doOp (
         left, regs[0], right, regs[1], rightTree, /*chain=*/true,
         myChainScale);
   }

   /**
    * Performs one primitive operation, records its stats, and applies the
    * failure policy.
    *
    * @param scale reference length for the reconditioning and quality
    * tolerances, or 0 to use the larger radius of the two meshes
    */
   private PolygonalMesh doOp (
      PolygonalMesh mesh0, RegionType r0, PolygonalMesh mesh1, RegionType r1,
      BVTree tree1, boolean chain, double scale) {
      long t0 = System.nanoTime();
      CSGStats stats = new CSGStats();
      stats.numInputFaces = mesh0.numFaces() + mesh1.numFaces();
      PolygonalMesh res = null;
      try {
         long tp = CsgProfiler.start();
         BVTree tree0 = getTree (mesh0, mesh1);
         if (tree1 == null) {
            tree1 = (mesh1 == mesh0 ? tree0 : getTree (mesh1, mesh0));
         }
         CsgProfiler.mark (CsgProfiler.Phase.BVH_BUILD, tp);
         res = runEngine (mesh0, tree0, mesh1, tree1, r0, r1, scale);
      }
      catch (RuntimeException e) {
         stats.exception = e;
      }
      stats.time = (System.nanoTime() - t0)*1e-9;
      setStats (stats, res, r0, r1);
      releaseEngineState();
      if (res != null && myCheckQuality) {
         double tol = QUALITY_TOL*(scale > 0 ? scale : myMaxLength/2);
         int[] cnts = badAndSheetCounts (res, tol);
         stats.numBadTriangles = cnts[0];
         stats.numSheetTriangles = cnts[1];
      }
      int stepIdx = -1;
      if (chain) {
         myStepStats.add (stats);
         stepIdx = myStepStats.size()-1;
      }
      myLastStats = stats;
      if (stats.status == CSGStats.Status.FAILED) {
         File[] files = myWriteErrorFiles ? writeErrorFiles (mesh0, mesh1) : null;
         boolean keep = (chain && myFailurePolicy == FailurePolicy.KEEP_PREVIOUS);
         if (myFailurePolicy == FailurePolicy.THROW || (res == null && !keep)) {
            String msg = "CSG operation failed" +
               (stepIdx >= 0 ? " at step " + stepIdx : "") + ": " + stats;
            throw new CSGException (
               msg, stepIdx, stats, files, stats.exception);
         }
         if (keep) {
            return mesh0;
         }
      }
      return res;
   }

   /**
    * Sets up the engine for one operation and runs it.
    */
   private PolygonalMesh runEngine (
      PolygonalMesh mesh0, BVTree tree0, PolygonalMesh mesh1, BVTree tree1,
      RegionType r0, RegionType r1, double scale) {
      double maxRadius = Math.max (
         RenderableUtils.getRadius (mesh0), RenderableUtils.getRadius (mesh1));
      myMesh0 = mesh0;
      myMesh1 = mesh1;
      myTree0 = tree0;
      myTree1 = tree1;
      myMaxLength = 2*maxRadius;
      myPositionTol = DOUBLE_PREC*maxRadius;
      myRelReconTol = myReconditionTol;
      myReconTol = myReconditionTol*(scale > 0 ? scale : maxRadius);
      setDebug (myCheckInvariants);
      return compute (r0, r1);
   }

   /**
    * Releases references held by the engine after an operation, so that a
    * long-lived builder does not retain the inputs or large work arrays.
    */
   private void releaseEngineState() {
      myMesh0 = null;
      myMesh1 = null;
      myTree0 = null;
      myTree1 = null;
      myM[0] = null;
      myM[1] = null;
      myKernel = null;
      myPreds = null;
      myMips = null;
      mySegs = null;
      myDivides = null;
      myEdgeMipStart = null;
      myEdgeMipIds = null;
      myEdgeMipLinked = null;
      myLevels = null;
      myCopyBase = null;
      myPos = null;
      myIsCut = null;
   }

   private void setStats (
      CSGStats stats, PolygonalMesh res, RegionType r0, RegionType r1) {
      if (stats.exception != null) {
         stats.status = CSGStats.Status.FAILED;
         return;
      }
      stats.numOutputFaces = res.numFaces();
      if (res.numFaces() == 0) {
         stats.isClosed = true;
         stats.isManifold = true;
      }
      else if (myOutTopologyKnown && numOutDuplicateDarts == 0 &&
               numOutUnusedVertices == 0) {
         // from the cleanup's edge pairing, avoiding the (costly) mesh
         // topology check: see ManifoldMeshBuilder.isManifold
         stats.isManifold = true;
         stats.isClosed = (numOutUnpairedDarts == 0);
         if (myCheckInvariants &&
             (res.isManifold() != stats.isManifold ||
              res.isClosed() != stats.isClosed)) {
            numTopologyMismatches++;
         }
      }
      else {
         stats.isManifold = res.isManifold();
         stats.isClosed = res.isClosed();
      }
      stats.numInvariantErrors = numInvariantErrors() + numTopologyMismatches;
      stats.numOpenLevelConflicts = numOpenLevelConflicts;
      stats.numOpenLevelRanges = numOpenLevelRanges;
      stats.numReconRemainingBad = numRemainingBad;
      stats.numSliverLoops = numOpenSliverLoops;
      stats.numDegenerate = (myPreds != null ? myPreds.numDegenerate : 0);
      stats.myCounts = countsString();
      boolean closedInputs =
         r0 != RegionType.NONE && r1 != RegionType.NONE &&
         myM[0].isClosed && myM[1].isClosed;
      if (stats.numInvariantErrors > 0 || !stats.isManifold ||
          (closedInputs && !stats.isClosed)) {
         stats.status = CSGStats.Status.FAILED;
      }
      else if (numOpenLevelConflicts > 0 || numOpenLevelRanges > 0) {
         stats.status = CSGStats.Status.WARNING;
      }
      else {
         stats.status = CSGStats.Status.OK;
      }
   }

   private File[] writeErrorFiles (PolygonalMesh mesh0, PolygonalMesh mesh1) {
      File dir = (myErrorFileDir != null ? myErrorFileDir : new File ("."));
      int cnt = myErrorFileCnt++;
      File[] files = new File[] {
         new File (dir, "csgError" + cnt + "_0.obj"),
         new File (dir, "csgError" + cnt + "_1.obj") };
      try {
         writeWorldMesh (mesh0, files[0]);
         writeWorldMesh (mesh1, files[1]);
      }
      catch (IOException e) {
         return null;
      }
      return files;
   }

   private static void writeWorldMesh (PolygonalMesh mesh, File file)
      throws IOException {
      PolygonalMesh copy = new PolygonalMesh (mesh);
      if (!mesh.meshToWorldIsIdentity()) {
         copy.setMeshToWorld (RigidTransform3d.IDENTITY);
         copy.transform (mesh.getMeshToWorld());
      }
      copy.write (file, "%.17g", /*zeroIndexed=*/false);
   }

   /**
    * Returns the minimum altitude of a triangular face.
    */
   static double altitude (Face f) {
      Point3d p0 = f.getVertex(0).pnt;
      Point3d p1 = f.getVertex(1).pnt;
      Point3d p2 = f.getVertex(2).pnt;
      Vector3d u = new Vector3d();
      Vector3d v = new Vector3d();
      Vector3d n = new Vector3d();
      u.sub (p1, p0);
      v.sub (p2, p0);
      n.cross (u, v);
      double lmax = Math.max (
         p0.distance(p1), Math.max (p1.distance(p2), p2.distance(p0)));
      return lmax == 0 ? 0 : n.norm()/lmax;
   }

   /**
    * Returns the number of bad triangles (minimum altitude {@code <= tol})
    * and sheet triangles of a mesh (see {@link
    * PolygonalMeshCheck#checkSheets}).
    */
   static int[] badAndSheetCounts (PolygonalMesh mesh, double tol) {
      PolygonalMeshCheck check = new PolygonalMeshCheck();
      check.setLengthTol (tol);
      check.checkSheets (mesh);
      return new int[] {
         check.getZeroAreaFaces().size(), check.getSheetFaces().size() };
   }

   // ------------------------------------------------------------------
   // Data classes
   // ------------------------------------------------------------------

   /**
    * Flat view of one input mesh, in world coordinates. Half-edge {@code
    * 3*f+k} is the k-th half-edge of face f, starting with {@code
    * face.firstHalfEdge()}.
    */
   static class MeshData {
      PolygonalMesh mesh;
      int meshNum;         // 0 or 1
      int vtxBase;         // global id of vertex 0
      Point3d[] pos;       // world coordinates
      double[] coords;     // world coordinates, flat
      Face[] faces;
      HalfEdge[] hes;      // 3 per face
      int[] faceVtxs;      // 3 per face: tail of each half-edge
      int[] faceOffs;      // 3*faceVtxs, offsets into coords
      int[] hePair;        // 3 per face: paired half-edge, -1 if open
      int[] heEdge;        // 3 per face: undirected edge index
      int[] edgeHe;        // per edge: canonical half-edge
      boolean isClosed;    // no open edges
      int infLevel;        // winding level at infinity: 1 if closed and
                           // inverted (negative volume), else 0
      boolean[] usedVtx;   // vertex is used by a face
      Point3d bmin = new Point3d();
      Point3d bmax = new Point3d();

      /**
       * Signed volume enclosed by the faces, about the bounding box
       * center to reduce round-off.
       */
      double signedVolume() {
         Point3d c = new Point3d();
         c.add (bmin, bmax);
         c.scale (0.5);
         Vector3d d0 = new Vector3d();
         Vector3d d1 = new Vector3d();
         Vector3d d2 = new Vector3d();
         Vector3d xprod = new Vector3d();
         double vol = 0;
         for (int f=0; f<faces.length; f++) {
            d0.sub (pos[faceVtxs[3*f]], c);
            d1.sub (pos[faceVtxs[3*f+1]], c);
            d2.sub (pos[faceVtxs[3*f+2]], c);
            xprod.cross (d1, d2);
            vol += d0.dot (xprod);
         }
         return vol/6;
      }

      MeshData (PolygonalMesh mesh, int meshNum, int vtxBase) {
         this.mesh = mesh;
         this.meshNum = meshNum;
         this.vtxBase = vtxBase;
         int nv = mesh.numVertices();
         int nf = mesh.numFaces();
         pos = new Point3d[nv];
         coords = new double[3*nv];
         bmin.set (Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                   Double.POSITIVE_INFINITY);
         bmax.set (Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY,
                   Double.NEGATIVE_INFINITY);
         RigidTransform3d TMW =
            (mesh.meshToWorldIsIdentity() ? null : mesh.getMeshToWorld());
         for (int i=0; i<nv; i++) {
            Point3d p = new Point3d (mesh.getVertex(i).pnt);
            if (TMW != null) {
               p.transform (TMW);
            }
            pos[i] = p;
            coords[3*i] = p.x;
            coords[3*i+1] = p.y;
            coords[3*i+2] = p.z;
         }
         faces = new Face[nf];
         hes = new HalfEdge[3*nf];
         faceVtxs = new int[3*nf];
         faceOffs = new int[3*nf];
         usedVtx = new boolean[nv];
         if (!mesh.isTriangular()) {
            throw new IllegalArgumentException (
               "mesh"+meshNum+" is not triangular");
         }
         // primary flags, read here while the half-edges are at hand
         boolean[] primary = new boolean[3*nf];
         for (int f=0; f<nf; f++) {
            Face face = mesh.getFace(f);
            faces[f] = face;
            HalfEdge he = face.firstHalfEdge();
            for (int k=0; k<3; k++) {
               int v = he.getTail().getIndex();
               hes[3*f+k] = he;
               primary[3*f+k] = he.isPrimary();
               faceVtxs[3*f+k] = v;
               faceOffs[3*f+k] = 3*v;
               if (!usedVtx[v]) {
                  usedVtx[v] = true;
                  bmin.min (pos[v]);
                  bmax.max (pos[v]);
               }
               he = he.getNext();
            }
         }
         // pairing. The pairing condition is symmetric, so each pair is
         // found once, from its first half-edge.
         hePair = new int[3*nf];
         Arrays.fill (hePair, -2);
         isClosed = (nf > 0);
         for (int he=0; he<3*nf; he++) {
            if (hePair[he] != -2) {
               continue;
            }
            int pair = oppositeFromMesh (he);
            if (pair != -1) {
               hePair[pair] = he;
            }
            else {
               isClosed = false;
            }
            hePair[he] = pair;
         }
         // A closed mesh with inward-facing normals (negative volume)
         // bounds the complement of its enclosed region: its winding
         // number is 1 at infinity.
         if (isClosed && signedVolume() < 0) {
            infLevel = 1;
         }
         // edges
         heEdge = new int[3*nf];
         Arrays.fill (heEdge, -1);
         int[] ehe = new int[3*nf];
         int ne = 0;
         for (int he=0; he<3*nf; he++) {
            if (heEdge[he] != -1) {
               continue;
            }
            int p = hePair[he];
            int canon = he;
            if (p != -1) {
               boolean prim = primary[he];
               boolean pprim = primary[p];
               if (prim != pprim) {
                  canon = (prim ? he : p);
               }
               heEdge[p] = ne;
            }
            heEdge[he] = ne;
            ehe[ne++] = canon;
         }
         edgeHe = Arrays.copyOf (ehe, ne);
      }

      /**
       * Paired half-edge of he from the mesh's opposite references, or
       * -1 if there is none.
       */
      private int oppositeFromMesh (int he) {
         HalfEdge opp = hes[he].opposite;
         if (opp != null && opp.opposite == hes[he] &&
             opp.getFace() != null) {
            int of = opp.getFace().getIndex();
            for (int k=0; k<3; k++) {
               if (hes[3*of+k] == opp) {
                  return 3*of+k;
               }
            }
         }
         return -1;
      }

      int numVertices() {
         return pos.length;
      }

      int numFaces() {
         return faces.length;
      }

      int numEdges() {
         return edgeHe.length;
      }

      /** Local tail vertex of a half-edge. */
      int tail (int he) {
         return faceVtxs[he];
      }

      /** Local head vertex of a half-edge. */
      int head (int he) {
         return faceVtxs[3*(he/3) + (he%3+1)%3];
      }

      boolean isCanonical (int he) {
         return edgeHe[heEdge[he]] == he;
      }

      /** Face on the canonical side of an edge. */
      int canonicalFace (int edge) {
         return edgeHe[edge]/3;
      }

      /** Face on the non-canonical side of an edge, or -1 if open. */
      int otherFace (int edge) {
         int p = hePair[edgeHe[edge]];
         return p < 0 ? -1 : p/3;
      }

      /** Normal of face f (not normalized), computed from positions. */
      void faceNormal (Vector3d nrm, int f) {
         Point3d p0 = pos[faceVtxs[3*f]];
         Point3d p1 = pos[faceVtxs[3*f+1]];
         Point3d p2 = pos[faceVtxs[3*f+2]];
         double ux = p1.x-p0.x, uy = p1.y-p0.y, uz = p1.z-p0.z;
         double vx = p2.x-p0.x, vy = p2.y-p0.y, vz = p2.z-p0.z;
         nrm.set (uy*vz-uz*vy, uz*vx-ux*vz, ux*vy-uy*vx);
      }
   }

   /** One edge-face hit; one output vertex. */
   static class Mip {
      int id;              // index in myMips; global id = myMipBase + id
      int meshNum;         // mesh of the edge
      int edge;            // undirected edge index in that mesh
      int face;            // face index in the other mesh
      int sigma;           // +1: tail in front of face, head behind
      double s;            // parameter along the canonical edge
      double sErr;         // bound on the error in s (1 if unknown)
      Point3d pos;
      int contour = -1;    // contour index
      int numSegs;         // number of segments using this mip

      public String toString() {
         return "mip"+id+"(m"+meshNum+" e"+edge+" f"+face+
            " sig"+sigma+" s="+s+" err="+sErr+" c"+contour+")";
      }
   }

   /** Intersection of one face pair. */
   static class Segment {
      int face0, face1;    // faces of M0 and M1
      int mipA, mipB;      // the pair's two mips
      int contour = -1;

      Segment (int face0, int face1, int mipA, int mipB) {
         this.face0 = face0;
         this.face1 = face1;
         this.mipA = mipA;
         this.mipB = mipB;
      }

      int face (int meshNum) {
         return meshNum == 0 ? face0 : face1;
      }
   }

   /** Mips of one face pair, while grouping. */
   private static class PairRec {
      int face0, face1;
      int[] mips = new int[2];
      int count;

      PairRec (int face0, int face1) {
         this.face0 = face0;
         this.face1 = face1;
      }

      void add (int mip) {
         if (count == mips.length) {
            mips = Arrays.copyOf (mips, 2*count);
         }
         mips[count++] = mip;
      }
   }

   /** Per-mesh operation parameters. */
   static class OpInfo {
      RegionType region;
      boolean flip;
      int c, kappa;        // inclusion I = c + kappa*w

      OpInfo (RegionType region, boolean flip) {
         this.region = region;
         this.flip = flip;
         if (region == RegionType.OUTSIDE) {
            c = 1;
            kappa = -1;
         }
         else if (region == RegionType.INSIDE) {
            c = 0;
            kappa = flip ? -1 : 1;
         }
      }

      int inclusion (int level) {
         return c + kappa*level;
      }
   }

   /** Directed half-edges of the faces of one mesh, as (start,end) ids. */
   private static class FaceHalfedges {
      long[][] myLists;
      int[] myCounts;

      FaceHalfedges (int nfaces) {
         myLists = new long[nfaces][];
         myCounts = new int[nfaces];
      }

      void add (int face, int start, int end) {
         long[] list = myLists[face];
         int cnt = myCounts[face];
         if (list == null) {
            list = new long[6];
            myLists[face] = list;
         }
         else if (cnt == list.length) {
            list = Arrays.copyOf (list, 2*cnt);
            myLists[face] = list;
         }
         list[cnt] = (((long)start) << 32) | (end & 0xffffffffL);
         myCounts[face] = cnt+1;
      }
   }

   static int heStart (long he) {
      return (int)(he >>> 32);
   }

   static int heEnd (long he) {
      return (int)he;
   }

   /** Loops of one face, ready for triangulation. */
   private static class FaceLoops {
      RigidTransform3d frame;
      ArrayList<int[]> outers = new ArrayList<>();
      ArrayList<ArrayList<int[]>> holes = new ArrayList<>(); // per outer
      ArrayList<int[]> orphans; // holes with no outer: emitted reversed
   }

   // ------------------------------------------------------------------
   // State
   // ------------------------------------------------------------------

   PolygonalMesh myMesh0;
   PolygonalMesh myMesh1;
   BVTree myTree0;
   BVTree myTree1;
   double myPositionTol;
   double myMaxLength;
   double myRelReconTol;
   double myReconTol;
   boolean myDebug = false;

   MeshData[] myM = new MeshData[2];
   OpInfo[] myOps = new OpInfo[2];
   CSGKernel myKernel;
   CSGPredicates myPreds;

   /**
    * If true (property csg.offset, default true), the symbolic perturbation
    * includes an infinitesimal offset of mesh0 along its vertex normals,
    * outward or inward depending on the operation, so that touching or
    * flush faces resolve without zero-thickness sheets. Otherwise, pure
    * index-keyed Simulation of Simplicity is used.
    */
   static boolean csgOffset =
      !System.getProperty ("csg.offset", "true").equals ("false");

   /**
    * Sign of the offset of mesh0 for an operation: +1 (grow) where touching
    * solids should merge, -1 (shrink) where they should separate, so that
    * flush faces end up wholly on one side of each other.
    */
   /**
    * Returns the sign of the eps offset of mesh 0 along its vertex
    * normals for the given regions: +1 (mesh 0 grown) if {@code r1} is
    * OUTSIDE, and -1 (shrunk) otherwise. The sign decides on which side
    * of mesh 1 the flush (coplanar) faces of either mesh fall.
    *
    * <p>For the four full operations this is the only consistent choice:
    * union (OUTSIDE, OUTSIDE) and M1 - M0 (INSIDE, OUTSIDE) need +1;
    * intersection (INSIDE, INSIDE) and M0 - M1 (OUTSIDE, INSIDE) need -1.
    * It is likewise forced for (NONE, OUTSIDE) and (NONE, INSIDE), which
    * are the mesh 1 halves of union and intersection. For (OUTSIDE, NONE)
    * and (INSIDE, NONE) no value is forced ((OUTSIDE, NONE) is the mesh 0
    * half of both union, +1, and M0 - M1, -1); -1 is used by convention,
    * so that a flush face of mesh 0 belongs to INSIDE where the outward
    * normals of the two meshes agree, and to OUTSIDE where they are
    * opposite.
    *
    * @param r0 region of mesh 0
    * @param r1 region of mesh 1
    * @return the offset sign, +1 or -1
    */
   static int offsetSign (RegionType r0, RegionType r1) {
      return r1 == RegionType.OUTSIDE ? 1 : -1;
   }

   ArrayList<Mip> myMips;
   ArrayList<Segment> mySegs;
   int myNumContours;
   boolean[][] myDivides;     // [mesh][contour]
   int[][] myEdgeMipStart;    // [mesh][edge], CSR into myEdgeMipIds
   int[][] myEdgeMipIds;      // [mesh], mip ids sorted along each edge
   boolean[][] myEdgeMipLinked; // [mesh], true if a mip is in the same
                              // cluster as the one before it on its edge
   int[][] myLevels;          // [mesh][vertex]
   int[][] myCopyBase;        // [mesh][vertex]: first extra copy id or -1
   int myMipBase;
   Point3d[] myPos;           // output positions, by global id
   boolean[][] myIsCut;       // [mesh][face]

   // ------------------------------------------------------------------
   // Counters (all expected to be zero, except informational ones)
   // ------------------------------------------------------------------

   int numBadPairs;           // face pairs without exactly 2 mips
   int numLevelConflicts;     // level conflicts, closed other mesh
   int numLevelCheckErrors;   // debug: levels inconsistent with rays
   int numPairUpMismatches;   // edges with unequal start/end counts
   int numBadSeams;           // segments whose two ends disagree
   int numSeamMismatches;     // debug: seam halfedges not opposite
   int numBadDegrees;         // face vertices with in/out degree != 1
   int numOpenLevelConflicts; // ill-posed open input, case (a)
   int numOpenLevelRanges;    // ill-posed open input, case (b)
   int numOpenSliverLoops;    // zero-area floating loops skipped (info)
   int numMipReorders;        // edges whose mips were reordered (info)
   int numOpenLevelIterLimit; // open-level redo loop hit its limit (info)
   int numUnpairedEdges;      // debug: unpaired raw output half-edges
   int numEarFallbacks;
   int numDuplicateEdges;
   int numWeldFallbacks;
   int numRemainingBad;
   int numSheetClusters;
   int numSplitVertices;

   // output topology from the cleanup (valid if myOutTopologyKnown)
   boolean myOutTopologyKnown;
   int numTopologyMismatches; // debug: flags differ from PolygonalMesh
   int numOutDuplicateDarts;
   int numOutUnpairedDarts;
   int numOutUnusedVertices;

   private void resetCounters() {
      myOutTopologyKnown = false;
      numTopologyMismatches = 0;
      numBadPairs = 0;
      numLevelConflicts = 0;
      numLevelCheckErrors = 0;
      numPairUpMismatches = 0;
      numBadSeams = 0;
      numSeamMismatches = 0;
      numBadDegrees = 0;
      numOpenLevelConflicts = 0;
      numOpenLevelRanges = 0;
      numOpenSliverLoops = 0;
      numMipReorders = 0;
      numOpenLevelIterLimit = 0;
      numUnpairedEdges = 0;
      numEarFallbacks = 0;
      numDuplicateEdges = 0;
      numWeldFallbacks = 0;
      numRemainingBad = 0;
      numSheetClusters = 0;
      numSplitVertices = 0;
      myPreds = null;
      myKernel = null;
   }

   String countsString() {
      return
         "badPairs=" + numBadPairs +
         " levelConflicts=" + numLevelConflicts +
         " levelCheck=" + numLevelCheckErrors +
         " pairUpMismatch=" + numPairUpMismatches +
         " badSeams=" + numBadSeams +
         " seamMismatch=" + numSeamMismatches +
         " badDegree=" + numBadDegrees +
         " openConflicts=" + numOpenLevelConflicts +
         " openRanges=" + numOpenLevelRanges +
         " sliverLoops=" + numOpenSliverLoops +
         " mipReorders=" + numMipReorders +
         " openIterLimit=" + numOpenLevelIterLimit +
         " unpaired=" + numUnpairedEdges +
         " earFallbacks=" + numEarFallbacks +
         " dupEdges=" + numDuplicateEdges +
         " weldFallbacks=" + numWeldFallbacks +
         " splitVtxs=" + numSplitVertices +
         " reconBad=" + numRemainingBad +
         " sheets=" + numSheetClusters +
         " badDirs=" + (myPreds != null ? myPreds.numBadDirs : 0);
   }

   /**
    * Returns the sum of the counters that indicate a violated invariant.
    */
   int numInvariantErrors() {
      return numBadPairs + numLevelConflicts + numLevelCheckErrors +
         numPairUpMismatches + numBadSeams + numSeamMismatches +
         numBadDegrees + numUnpairedEdges;
   }

   // ------------------------------------------------------------------
   // Configuration and entry point
   // ------------------------------------------------------------------

   /**
    * Creates an engine for two meshes.
    *
    * @param mesh0 first mesh
    * @param mesh1 second mesh
    * @param tree0 bounding volume tree for mesh0
    * @param tree1 bounding volume tree for mesh1
    * @param positionTol absolute position tolerance
    * @param maxLength upper bound on edge lengths and on the separation of
    * points in overlapping leaf nodes (twice the larger mesh radius)
    * @param relReconTol relative recondition tolerance (0 = off)
    * @param reconTol absolute recondition tolerance
    */
   CSGBuilder (
      PolygonalMesh mesh0, PolygonalMesh mesh1, BVTree tree0, BVTree tree1,
      double positionTol, double maxLength,
      double relReconTol, double reconTol) {
      myMesh0 = mesh0;
      myMesh1 = mesh1;
      myTree0 = tree0;
      myTree1 = tree1;
      myPositionTol = positionTol;
      myMaxLength = maxLength;
      myRelReconTol = relReconTol;
      myReconTol = reconTol;
   }

   /**
    * Enables extra invariant checks (second ray per component, raw output
    * pairing).
    */
   void setDebug (boolean enable) {
      myDebug = enable;
   }

   /**
    * Computes the CSG mesh. Either region may be NONE.
    */
   PolygonalMesh compute (RegionType regions0, RegionType regions1) {
      long tp = CsgProfiler.start();
      resetCounters();
      myOps[0] = new OpInfo (
         regions0, regions1 != RegionType.NONE &&
         regions0 == RegionType.INSIDE && regions1 == RegionType.OUTSIDE);
      myOps[1] = new OpInfo (
         regions1, regions0 != RegionType.NONE &&
         regions0 == RegionType.OUTSIDE && regions1 == RegionType.INSIDE);
      myM[0] = new MeshData (myMesh0, 0, 0);
      myM[1] = new MeshData (myMesh1, 1, myMesh0.numVertices());
      myMipBase = myM[0].numVertices() + myM[1].numVertices();
      int sgn = csgOffset ? offsetSign (regions0, regions1) : 0;
      if (sgn != 0) {
         myPreds = new CSGPredicates (myMesh0, myM[0].pos, sgn);
      }
      else {
         myPreds = new CSGPredicates (myM[0].numVertices(), null);
      }
      myKernel = new CSGKernel (
         myM[0], myM[1], myTree0, myTree1, myMaxLength, myPreds);
      tp = CsgProfiler.mark (CsgProfiler.Phase.SETUP, tp);

      // step 1: mips
      ArrayList<BVNode> nodes0 = new ArrayList<BVNode>();
      ArrayList<BVNode> nodes1 = new ArrayList<BVNode>();
      myTree0.intersectTree (nodes0, nodes1, myTree1);
      tp = CsgProfiler.mark (CsgProfiler.Phase.BVH_TRAVERSE, tp);
      findMips (nodes0, nodes1);
      tp = CsgProfiler.mark (CsgProfiler.Phase.MIP_SCAN, tp);

      // steps 2, 3: segments and contours
      findSegments();
      groupContours();
      classifyContours();
      tp = CsgProfiler.mark (CsgProfiler.Phase.SEGMENTS, tp);

      // step 4: levels
      myEdgeMipStart = new int[2][];
      myEdgeMipIds = new int[2][];
      myEdgeMipLinked = new boolean[2][];
      myLevels = new int[2][];
      for (int m=0; m<2; m++) {
         if (myOps[m].region != RegionType.NONE) {
            buildEdgeMips (m);
            myLevels[m] = computeLevels (m);
         }
      }
      for (int m=0; m<2; m++) {
         if (myOps[m].region != RegionType.NONE) {
            reorderEdgeMips (m);
         }
      }
      tp = CsgProfiler.mark (CsgProfiler.Phase.LEVELS, tp);

      // vertex copies and output positions
      allocateVertices();

      // steps 5, 6: edge pieces and seam half-edges
      FaceHalfedges[] faceHes = new FaceHalfedges[2];
      myIsCut = new boolean[2][];
      for (int m=0; m<2; m++) {
         if (myOps[m].region != RegionType.NONE) {
            myIsCut[m] = findCutFaces (m);
            faceHes[m] = new FaceHalfedges (myM[m].numFaces());
            addEdgePieces (m, faceHes[m]);
         }
      }
      addSeamHalfedges (faceHes);
      tp = CsgProfiler.mark (CsgProfiler.Phase.EDGE_PIECES, tp);

      // step 7: face assembly
      LongHashSet edgeSet = new LongHashSet();
      Polygon3dTriangulator triangulator = new Polygon3dTriangulator();
      triangulator.setEdgeSet (edgeSet);
      triangulator.setTolerance (100*myPositionTol);
      triangulator.setPreferZeroBridges (true);
      triangulator.setImproveTriangles (csgFlip);
      FaceLoops[][] faceLoops = new FaceLoops[2][];
      for (int m=0; m<2; m++) {
         if (myOps[m].region != RegionType.NONE) {
            faceLoops[m] = assembleFaces (m, faceHes[m], triangulator);
         }
      }
      tp = CsgProfiler.mark (CsgProfiler.Phase.ASSEMBLY, tp);

      // step 8: triangulation
      ArrayList<int[]> tris = new ArrayList<>();
      for (int m=0; m<2; m++) {
         if (myOps[m].region != RegionType.NONE) {
            emitFaces (m, faceLoops[m], triangulator, tris);
         }
      }
      numEarFallbacks = triangulator.numFallbackEars();
      numDuplicateEdges = triangulator.numDuplicateEdges();
      if (myDebug &&
          myOps[0].region != RegionType.NONE &&
          myOps[1].region != RegionType.NONE &&
          myM[0].isClosed && myM[1].isClosed) {
         numUnpairedEdges = countUnpairedEdges (tris);
      }
      tp = CsgProfiler.mark (CsgProfiler.Phase.TRIANGULATE, tp);

      // step 9: cleanup and mesh build
      boolean[] isMip = new boolean[myPos.length];
      for (int gid=myMipBase; gid<myMipBase+myMips.size(); gid++) {
         isMip[gid] = true;
      }
      ManifoldMeshBuilder builder =
         createMeshBuilder (myPositionTol, myRelReconTol, myReconTol);
      PolygonalMesh mesh = builder.build (myPos, tris, isMip);
      numWeldFallbacks = builder.numWeldFallbacks();
      numRemainingBad = builder.numRemainingBad();
      numSheetClusters = builder.numSheetClusters();
      numSplitVertices = builder.numSplitVertices();
      myOutTopologyKnown = builder.isTopologyKnown();
      numOutDuplicateDarts = builder.numDuplicateEdges();
      numOutUnpairedDarts = builder.numUnpairedEdges();
      numOutUnusedVertices = builder.numUnusedVertices();
      if (CsgProfiler.enabled) {
         CsgProfiler.count (
            CsgProfiler.Count.FILTER_FAILS, myPreds.numFilterFails);
         CsgProfiler.count (
            CsgProfiler.Count.EXACT_DIFF, myPreds.numExactDiff);
         CsgProfiler.count (
            CsgProfiler.Count.FILTERED_D1, myPreds.numFilteredD1);
         CsgProfiler.count (
            CsgProfiler.Count.FULL_EXPANSION, myPreds.numFullExpansion);
         CsgProfiler.count (
            CsgProfiler.Count.OPEN_ITER_LIMIT, numOpenLevelIterLimit);
         CsgProfiler.count (
            CsgProfiler.Count.PLANE_CACHE_HITS,
            myKernel.numPlaneSignCacheHits);
      }
      return mesh;
   }

   // ------------------------------------------------------------------
   // Step 1: mips
   // ------------------------------------------------------------------

   private void findMips (
      ArrayList<BVNode> nodes0, ArrayList<BVNode> nodes1) {
      myMips = new ArrayList<>();
      final LongHashSet found = new LongHashSet();
      CSGKernel.HitHandler handler = new CSGKernel.HitHandler() {
         public void hit (
            int edgeMesh, int edge, int face, int sigma, double s,
            double sErr, Point3d pos) {
            long key =
               (((long)(2*edge+edgeMesh)) << 32) | (face & 0xffffffffL);
            if (!found.add (key)) {
               return;
            }
            Mip mip = new Mip();
            mip.id = myMips.size();
            mip.meshNum = edgeMesh;
            mip.edge = edge;
            mip.face = face;
            mip.sigma = sigma;
            mip.pos = new Point3d (pos);
            mip.s = s;
            mip.sErr = sErr;
            myMips.add (mip);
         }
      };
      myKernel.scan (handler, nodes0, nodes1);
   }

   // ------------------------------------------------------------------
   // Step 2: segments
   // ------------------------------------------------------------------

   private void findSegments() {
      int nf1 = myM[1].numFaces();
      LongHashMap<PairRec> pairMap = new LongHashMap<>();
      ArrayList<PairRec> pairs = new ArrayList<>();
      for (Mip mip : myMips) {
         MeshData E = myM[mip.meshNum];
         int fa = E.canonicalFace (mip.edge);
         int fb = E.otherFace (mip.edge);
         for (int i=0; i<2; i++) {
            int fe = (i == 0 ? fa : fb);
            if (fe < 0) {
               continue;
            }
            int f0 = (mip.meshNum == 0 ? fe : mip.face);
            int f1 = (mip.meshNum == 0 ? mip.face : fe);
            long key = ((long)f0)*nf1 + f1;
            PairRec rec = pairMap.get (key);
            if (rec == null) {
               rec = new PairRec (f0, f1);
               pairMap.put (key, rec);
               pairs.add (rec);
            }
            rec.add (mip.id);
         }
      }
      mySegs = new ArrayList<>(pairs.size());
      for (PairRec rec : pairs) {
         if (rec.count == 2) {
            addSegment (rec.face0, rec.face1, rec.mips[0], rec.mips[1]);
         }
         else {
            numBadPairs++;
            pairUpSegmentMips (rec);
         }
      }
   }

   private void addSegment (int face0, int face1, int mipA, int mipB) {
      mySegs.add (new Segment (face0, face1, mipA, mipB));
      myMips.get(mipA).numSegs++;
      myMips.get(mipB).numSegs++;
   }

   /**
    * Fallback for a face pair with other than two mips: orders the mips
    * along the line of intersection of the two face planes and pairs
    * consecutive ones. An odd one is left out.
    */
   private void pairUpSegmentMips (PairRec rec) {
      if (rec.count < 2) {
         return;
      }
      Vector3d n0 = new Vector3d();
      Vector3d n1 = new Vector3d();
      myM[0].faceNormal (n0, rec.face0);
      myM[1].faceNormal (n1, rec.face1);
      final Vector3d dir = new Vector3d();
      dir.cross (n0, n1);
      Integer[] ids = new Integer[rec.count];
      for (int i=0; i<rec.count; i++) {
         ids[i] = rec.mips[i];
      }
      Arrays.sort (ids, new Comparator<Integer>() {
         public int compare (Integer a, Integer b) {
            double da = dir.dot (myMips.get(a).pos);
            double db = dir.dot (myMips.get(b).pos);
            return da < db ? -1 : (da > db ? 1 : Integer.compare (a, b));
         }
      });
      for (int i=0; i+1<ids.length; i+=2) {
         addSegment (rec.face0, rec.face1, ids[i], ids[i+1]);
      }
   }

   // ------------------------------------------------------------------
   // Step 3: contours
   // ------------------------------------------------------------------

   private void groupContours() {
      IntUnionFind uf = new IntUnionFind (myMips.size());
      for (Segment seg : mySegs) {
         uf.union (seg.mipA, seg.mipB, 0);
      }
      int[] cidx = new int[myMips.size()];
      Arrays.fill (cidx, -1);
      int nc = 0;
      for (Mip mip : myMips) {
         int r = uf.find (mip.id);
         if (cidx[r] == -1) {
            cidx[r] = nc++;
         }
         mip.contour = cidx[r];
      }
      for (Segment seg : mySegs) {
         seg.contour = myMips.get(seg.mipA).contour;
      }
      myNumContours = nc;
   }

   /**
    * A contour divides mesh m unless it has an end at a mip of an open edge
    * of the other mesh (crossing a face of m).
    */
   private void classifyContours() {
      myDivides = new boolean[2][myNumContours];
      Arrays.fill (myDivides[0], true);
      Arrays.fill (myDivides[1], true);
      for (Mip mip : myMips) {
         if (mip.numSegs == 1 && myM[mip.meshNum].otherFace (mip.edge) < 0) {
            myDivides[1-mip.meshNum][mip.contour] = false;
         }
      }
   }

   // ------------------------------------------------------------------
   // Step 4: levels
   // ------------------------------------------------------------------

   /**
    * Builds the lists of mips on each edge of mesh m, sorted along the
    * edge's canonical direction by parameter s, with ties broken by mip
    * id. Also marks clusters: maximal runs of mips whose order along the
    * edge is uncertain within the error bounds of their parameters. A
    * cluster ends only where the error intervals of all mips before the
    * boundary lie below those of all mips after it (an interval test, so
    * that a mip with a wide interval links everything it overlaps).
    */
   private void buildEdgeMips (int m) {
      MeshData M = myM[m];
      int ne = M.numEdges();
      int[] start = new int[ne+1];
      for (Mip mip : myMips) {
         if (mip.meshNum == m) {
            start[mip.edge+1]++;
         }
      }
      for (int e=0; e<ne; e++) {
         start[e+1] += start[e];
      }
      int[] ids = new int[start[ne]];
      boolean[] linked = new boolean[start[ne]];
      int[] fill = Arrays.copyOf (start, ne);
      for (Mip mip : myMips) {
         if (mip.meshNum == m) {
            ids[fill[mip.edge]++] = mip.id;
         }
      }
      for (int e=0; e<ne; e++) {
         int k0 = start[e];
         int k1 = start[e+1];
         // insertion sort; lists are short
         for (int i=k0+1; i<k1; i++) {
            int id = ids[i];
            Mip b = myMips.get(id);
            int j = i-1;
            while (j >= k0 && mipPrecedes (b, myMips.get(ids[j]))) {
               ids[j+1] = ids[j];
               j--;
            }
            ids[j+1] = id;
         }
         if (k1-k0 > 1) {
            // a cluster boundary lies between positions k-1 and k only if
            // every mip before it lies certainly before every mip after
            // it: max (s+sErr) over the prefix, plus tol, is below min
            // (s-sErr) over the suffix
            double tol = edgeParameterTol (M, e);
            double[] sufMin = new double[k1-k0];
            double min = Double.POSITIVE_INFINITY;
            for (int k=k1-1; k>k0; k--) {
               Mip q = myMips.get(ids[k]);
               min = Math.min (min, q.s-q.sErr);
               sufMin[k-k0] = min;
            }
            double prefMax = Double.NEGATIVE_INFINITY;
            for (int k=k0+1; k<k1; k++) {
               Mip q = myMips.get(ids[k-1]);
               prefMax = Math.max (prefMax, q.s+q.sErr);
               linked[k] = !(prefMax + tol < sufMin[k-k0]);
            }
         }
      }
      myEdgeMipStart[m] = start;
      myEdgeMipIds[m] = ids;
      myEdgeMipLinked[m] = linked;
   }

   /**
    * Sort order of mips on an edge: by parameter, then by id.
    */
   private static boolean mipPrecedes (Mip a, Mip b) {
      return a.s < b.s || (a.s == b.s && a.id < b.id);
   }

   /**
    * Position tolerance of mesh m, in units of the parameter along edge e.
    */
   private double edgeParameterTol (MeshData M, int e) {
      int he = M.edgeHe[e];
      double len = M.pos[M.tail(he)].distance (M.pos[M.head(he)]);
      return len > 0 ? myPositionTol/len : Double.POSITIVE_INFINITY;
   }

   /**
    * Returns true if the parameters of two mips on the same edge are within
    * their combined error bounds plus {@code tol}, so that their order
    * along the edge cannot be determined from the parameters.
    */
   private static boolean mipsOverlap (Mip a, Mip b, double tol) {
      return Math.abs (a.s-b.s) <= a.sErr + b.sErr + tol;
   }

   /**
    * Reorders the dividing mips on each edge of mesh m, where their order
    * is uncertain, to keep the inclusion along the edge as close to 0 as
    * possible, which avoids reversed or overlapping pieces between mips
    * that are misordered by round-off. Walking from the tail, the next mip
    * is normally the first one not yet placed; but if that would increase
    * |I|, and the first unplaced mip of the other kind (start or end)
    * would not, and overlaps (see {@link #mipsOverlap}) every unplaced mip
    * before it, that one is placed instead; at I = 0 a start is preferred.
    * The relative order among starts, and among ends, is preserved, so the
    * pairing of starts with ends in {@link #addEdgePieces}, and hence the
    * topology, is unchanged. The parameters are then made nondecreasing
    * along each list (see {@link #makeParametersMonotone}). This affects
    * geometry only.
    */
   private void reorderEdgeMips (int m) {
      MeshData M = myM[m];
      OpInfo op = myOps[m];
      boolean[] div = myDivides[m];
      int[] levels = myLevels[m];
      int[] start = myEdgeMipStart[m];
      int[] ids = myEdgeMipIds[m];
      int[] slots = new int[8];
      int[] dids = new int[8];
      boolean[] placed = new boolean[8];
      for (int e=0; e<M.numEdges(); e++) {
         int k0 = start[e];
         int k1 = start[e+1];
         if (k1-k0 == 0) {
            continue;
         }
         int he = M.edgeHe[e];
         int t = M.tail (he);
         if (levels[t] != OMIT && k1-k0 > 1) {
            if (k1-k0 > slots.length) {
               slots = new int[k1-k0];
               dids = new int[k1-k0];
               placed = new boolean[k1-k0];
            }
            int n = 0;
            for (int k=k0; k<k1; k++) {
               if (div[myMips.get(ids[k]).contour]) {
                  slots[n] = k;
                  dids[n] = ids[k];
                  placed[n] = false;
                  n++;
               }
            }
            if (n > 1) {
               double tol = edgeParameterTol (M, e);
               int I = op.inclusion (levels[t]);
               boolean changed = false;
               for (int i=0; i<n; i++) {
                  int first = -1, nextStart = -1, nextEnd = -1;
                  for (int j=0; j<n && (nextStart == -1 || nextEnd == -1); j++) {
                     if (!placed[j]) {
                        if (first == -1) {
                           first = j;
                        }
                        if (isStartMip (op, dids[j])) {
                           if (nextStart == -1) nextStart = j;
                        }
                        else {
                           if (nextEnd == -1) nextEnd = j;
                        }
                     }
                  }
                  int pick = first;
                  int cand = (I > 0 ? nextEnd : nextStart);
                  if (cand != -1 && cand != first) {
                     Mip c = myMips.get(dids[cand]);
                     boolean ok = true;
                     for (int j=first; j<cand && ok; j++) {
                        if (!placed[j]) {
                           ok = mipsOverlap (myMips.get(dids[j]), c, tol);
                        }
                     }
                     if (ok) {
                        pick = cand;
                        changed = true;
                     }
                  }
                  placed[pick] = true;
                  ids[slots[i]] = dids[pick];
                  I += (isStartMip (op, dids[pick]) ? 1 : -1);
               }
               if (changed) {
                  numMipReorders++;
               }
            }
         }
         if (k1-k0 > 1) {
            makeParametersMonotone (M, e, ids, k0, k1);
         }
      }
   }

   /**
    * Mips whose parameter error bound is at least this (as a fraction of
    * the edge) take no part in {@link #makeParametersMonotone}.
    */
   static final double PAVA_MAX_SERR = 0.5;

   /**
    * Makes the parameters of the mips ids[k0..k1-1] on edge e
    * nondecreasing, by weighted isotonic regression (pool adjacent
    * violators) with weights 1/(sErr + tol)^2, so that mips with
    * uncertain parameters move and those with accurate ones essentially
    * do not. Mips with sErr {@code >=} {@link #PAVA_MAX_SERR} (edges lying
    * nearly in the other mesh's face plane, whose parameter carries no
    * information) are left out and keep their positions: moving them
    * along the edge can carry them past neighbouring seam vertices and
    * invert thin triangles. Recomputes the positions of mips whose
    * parameter changed.
    */
   private void makeParametersMonotone (
      MeshData M, int e, int[] ids, int k0, int k1) {
      int n = k1-k0;
      boolean sorted = true;
      for (int k=k0+1; k<k1 && sorted; k++) {
         sorted = myMips.get(ids[k-1]).s <= myMips.get(ids[k]).s;
      }
      if (sorted) {
         return;
      }
      double tol = edgeParameterTol (M, e);
      if (Double.isInfinite (tol)) {
         tol = 1;
      }
      // positions in ids of the mips taking part
      int[] sub = new int[n];
      int ns = 0;
      for (int k=k0; k<k1; k++) {
         if (myMips.get(ids[k]).sErr < PAVA_MAX_SERR) {
            sub[ns++] = k;
         }
      }
      // blocks: value, weight, number of mips
      double[] bval = new double[n];
      double[] bwgt = new double[n];
      int[] bcnt = new int[n];
      int nb = 0;
      for (int j=0; j<ns; j++) {
         Mip mip = myMips.get(ids[sub[j]]);
         double d = mip.sErr + tol;
         double w = 1/(d*d);
         double v = mip.s;
         int c = 1;
         while (nb > 0 && bval[nb-1] > v) {
            nb--;
            double wsum = bwgt[nb] + w;
            v = (bwgt[nb]*bval[nb] + w*v)/wsum;
            w = wsum;
            c += bcnt[nb];
         }
         bval[nb] = Math.max (0, Math.min (1, v));
         bwgt[nb] = w;
         bcnt[nb] = c;
         nb++;
      }
      int he = M.edgeHe[e];
      Point3d pt = M.pos[M.tail (he)];
      Point3d ph = M.pos[M.head (he)];
      int j = 0;
      for (int b=0; b<nb; b++) {
         for (int i=0; i<bcnt[b]; i++, j++) {
            Mip mip = myMips.get(ids[sub[j]]);
            if (mip.s != bval[b]) {
               mip.s = bval[b];
               mip.pos.combine (1-mip.s, pt, mip.s, ph);
            }
         }
      }
   }

   /**
    * True if the mip starts a piece along its edge for the operation op,
    * i.e., increases the inclusion.
    */
   private boolean isStartMip (OpInfo op, int id) {
      return op.kappa*myMips.get(id).sigma > 0;
   }

   /**
    * Computes the level of every vertex of mesh m with respect to the other
    * mesh, or OMIT for vertices of components left out.
    */
   private int[] computeLevels (int m) {
      MeshData M = myM[m];
      MeshData N = myM[1-m];
      boolean[] div = myDivides[m];
      int[] start = myEdgeMipStart[m];
      int[] ids = myEdgeMipIds[m];
      IntUnionFind uf;
      boolean redo;
      int iter = 0;
      do {
         uf = new IntUnionFind (M.numVertices());
         redo = false;
         for (int e=0; e<M.numEdges(); e++) {
            int he = M.edgeHe[e];
            int d = 0;
            for (int k=start[e]; k<start[e+1]; k++) {
               Mip mip = myMips.get(ids[k]);
               if (div[mip.contour]) {
                  d += mip.sigma;
               }
            }
            if (!uf.union (M.tail(he), M.head(he), d)) {
               if (N.isClosed) {
                  numLevelConflicts++;
               }
               else {
                  // ill-posed open input: treat the contours as not
                  // dividing this mesh
                  for (int k=start[e]; k<start[e+1]; k++) {
                     Mip mip = myMips.get(ids[k]);
                     if (div[mip.contour]) {
                        div[mip.contour] = false;
                        numOpenLevelConflicts++;
                        redo = true;
                     }
                  }
               }
            }
         }
      }
      while (redo && ++iter < 10);
      if (redo) {
         numOpenLevelIterLimit++;
      }

      int nv = M.numVertices();
      int[] levels = new int[nv];
      if (N.isClosed) {
         int[] rootLevel = new int[nv];
         boolean[] rootSet = new boolean[nv];
         for (int v=0; v<nv; v++) {
            if (!M.usedVtx[v]) {
               continue;
            }
            int r = uf.find (v);
            if (!rootSet[r]) {
               rootLevel[r] =
                  myKernel.rayLevel (M, v, N) + N.infLevel - uf.offset (v);
               rootSet[r] = true;
            }
            levels[v] = rootLevel[r] + uf.offset (v);
         }
         if (myDebug) {
            checkLevels (m, uf, levels);
         }
      }
      else {
         anchorOpenLevels (m, uf, levels);
      }
      return levels;
   }

   /**
    * Debug check: for each component, a second vertex is ray tested, and
    * for every edge w(h) - w(t) is compared with the sum of crossing signs.
    */
   private void checkLevels (int m, IntUnionFind uf, int[] levels) {
      MeshData M = myM[m];
      MeshData N = myM[1-m];
      int nv = M.numVertices();
      boolean[] checked = new boolean[nv];
      int[] first = new int[nv];
      Arrays.fill (first, -1);
      for (int v=0; v<nv; v++) {
         if (!M.usedVtx[v]) {
            continue;
         }
         int r = uf.find (v);
         if (first[r] == -1) {
            first[r] = v;
         }
         else if (!checked[r]) {
            checked[r] = true;
            if (myKernel.rayLevel (M, v, N) + N.infLevel != levels[v]) {
               numLevelCheckErrors++;
            }
         }
      }
      int[] start = myEdgeMipStart[m];
      int[] ids = myEdgeMipIds[m];
      for (int e=0; e<M.numEdges(); e++) {
         int he = M.edgeHe[e];
         int d = 0;
         for (int k=start[e]; k<start[e+1]; k++) {
            d += myMips.get(ids[k]).sigma;
         }
         if (levels[M.head(he)] - levels[M.tail(he)] != d) {
            numLevelCheckErrors++;
         }
      }
   }

   /**
    * Anchors the levels of mesh m when the other mesh is open, so that
    * the minimum level of each component (over its vertices, the regions
    * between mips along its edges, and the inside of floating loops) is 0;
    * components whose levels range over more than 0 and 1 (ill-posed
    * input) are instead anchored to put the most vertices at 0 or 1.
    * Floating loops of zero area (within the position tolerance or
    * round-off) are ignored. Components with no dividing contour are given
    * level OMIT if there are any segments, and 0 otherwise.
    */
   private void anchorOpenLevels (int m, IntUnionFind uf, int[] levels) {
      MeshData M = myM[m];
      int nv = M.numVertices();
      boolean[] div = myDivides[m];
      boolean[] active = new boolean[nv];
      int[] minLevel = new int[nv];
      int[] maxLevel = new int[nv];
      Arrays.fill (minLevel, Integer.MAX_VALUE);
      Arrays.fill (maxLevel, Integer.MIN_VALUE);
      for (Mip mip : myMips) {
         if (mip.meshNum == m && div[mip.contour]) {
            active[uf.find (M.tail (M.edgeHe[mip.edge]))] = true;
         }
      }
      // floating loops: dividing contours whose mips all lie on edges of
      // the other mesh within a single face of m
      int[] loopFace = new int[myNumContours];
      Arrays.fill (loopFace, -2);
      for (Mip mip : myMips) {
         int c = mip.contour;
         if (mip.meshNum == m) {
            loopFace[c] = -1;
         }
         else if (loopFace[c] == -2) {
            loopFace[c] = mip.face;
         }
         else if (loopFace[c] != mip.face) {
            loopFace[c] = -1;
         }
      }
      double[] loopArea = new double[myNumContours];
      double[] loopAbs = new double[myNumContours];
      double[] loopLen = new double[myNumContours];
      int[] loopSegs = new int[myNumContours];
      Vector3d nrm = new Vector3d();
      for (Segment seg : mySegs) {
         int c = seg.contour;
         if (loopFace[c] < 0 || !div[c]) {
            continue;
         }
         // direction with kappa = 1: then w(left) - w(right) = 1
         Mip a = myMips.get(seg.mipA);
         Mip b = myMips.get(seg.mipB);
         boolean startsAtA = seamStartsAt (a, seg, m, 1);
         Point3d q0 = startsAtA ? a.pos : b.pos;
         Point3d q1 = startsAtA ? b.pos : a.pos;
         M.faceNormal (nrm, loopFace[c]);
         // twice the signed area contribution, about nrm, relative to the
         // first face vertex to avoid cancellation far from the origin
         Point3d o = M.pos[M.faceVtxs[3*loopFace[c]]];
         double x0 = q0.x-o.x, y0 = q0.y-o.y, z0 = q0.z-o.z;
         double x1 = q1.x-o.x, y1 = q1.y-o.y, z1 = q1.z-o.z;
         double cx = y0*z1-z0*y1;
         double cy = z0*x1-x0*z1;
         double cz = x0*y1-y0*x1;
         loopArea[c] += nrm.x*cx + nrm.y*cy + nrm.z*cz;
         loopAbs[c] +=
            Math.abs(nrm.x)*(Math.abs(y0*z1)+Math.abs(z0*y1)) +
            Math.abs(nrm.y)*(Math.abs(z0*x1)+Math.abs(x0*z1)) +
            Math.abs(nrm.z)*(Math.abs(x0*y1)+Math.abs(y0*x1));
         loopLen[c] += q0.distance (q1);
         loopSegs[c]++;
      }
      for (int c=0; c<myNumContours; c++) {
         if (loopFace[c] >= 0 && div[c]) {
            int v = M.faceVtxs[3*loopFace[c]];
            int r = uf.find (v);
            active[r] = true;
            // a loop whose area is zero within the position tolerance, or
            // within round-off, has no reliable sign and encloses no
            // significant region, so it does not take part in the anchor
            double area = Math.abs (loopArea[c])/2;
            if (area <= myPositionTol*loopLen[c] ||
                area <= 8*loopSegs[c]*Math.ulp(1.0)*loopAbs[c]) {
               numOpenSliverLoops++;
               continue;
            }
            int inner = uf.offset (v) + (loopArea[c] > 0 ? 1 : -1);
            minLevel[r] = Math.min (minLevel[r], inner);
            maxLevel[r] = Math.max (maxLevel[r], inner);
         }
      }
      for (int v=0; v<nv; v++) {
         if (M.usedVtx[v]) {
            int r = uf.find (v);
            int off = uf.offset (v);
            minLevel[r] = Math.min (minLevel[r], off);
            maxLevel[r] = Math.max (maxLevel[r], off);
         }
      }
      // levels between the mips along each edge, which include the levels
      // of regions bounded by contours that cross edges but contain no
      // vertex; the order within a cluster is uncertain, so levels are
      // taken only after whole clusters
      int[] start = myEdgeMipStart[m];
      int[] ids = myEdgeMipIds[m];
      boolean[] linked = myEdgeMipLinked[m];
      for (int e=0; e<M.numEdges(); e++) {
         int tail = M.tail (M.edgeHe[e]);
         int r = uf.find (tail);
         int lev = uf.offset (tail);
         int k1 = start[e+1];
         for (int k=start[e]; k<k1; k++) {
            Mip mip = myMips.get(ids[k]);
            if (div[mip.contour]) {
               lev += mip.sigma;
            }
            if (k+1 == k1 || !linked[k+1]) {
               minLevel[r] = Math.min (minLevel[r], lev);
               maxLevel[r] = Math.max (maxLevel[r], lev);
            }
         }
      }
      // ill-posed components (level range > 1, which near-coincident
      // geometry can cause through thin regions): anchor so that as many
      // vertices as possible have level 0 or 1, rather than letting a thin
      // region at an extreme level shift the whole component
      int[] base = new int[nv];
      for (int v=0; v<nv; v++) {
         if (M.usedVtx[v]) {
            int r = uf.find (v);
            if (active[r] && v == r) {
               base[r] = minLevel[r];
            }
         }
      }
      HashMap<Integer,int[]> hists = null;
      for (int v=0; v<nv; v++) {
         if (!M.usedVtx[v]) {
            continue;
         }
         int r = uf.find (v);
         if (active[r] && maxLevel[r] - minLevel[r] > 1) {
            if (hists == null) {
               hists = new HashMap<>();
            }
            int[] hist = hists.get (r);
            if (hist == null) {
               hist = new int[maxLevel[r]-minLevel[r]+1];
               hists.put (r, hist);
               numOpenLevelRanges++;
            }
            hist[uf.offset(v)-minLevel[r]]++;
         }
      }
      if (hists != null) {
         for (Map.Entry<Integer,int[]> entry : hists.entrySet()) {
            int r = entry.getKey();
            int[] hist = entry.getValue();
            int bestb = 0;
            int bestCnt = -1;
            for (int b=0; b+1<hist.length; b++) {
               int cnt = hist[b] + hist[b+1];
               if (cnt > bestCnt) {
                  bestCnt = cnt;
                  bestb = b;
               }
            }
            base[r] = minLevel[r] + bestb;
         }
      }
      int omitLevel = (mySegs.size() > 0 ? OMIT : 0);
      for (int v=0; v<nv; v++) {
         if (!M.usedVtx[v]) {
            continue;
         }
         int r = uf.find (v);
         if (active[r]) {
            levels[v] = uf.offset (v) - base[r];
         }
         else {
            levels[v] = omitLevel;
         }
      }
   }

   // ------------------------------------------------------------------
   // Vertex copies
   // ------------------------------------------------------------------

   /**
    * Allocates global ids for extra copies of vertices with |I| &gt; 1 and
    * creates the output position array.
    */
   private void allocateVertices() {
      int next = myMipBase + myMips.size();
      myCopyBase = new int[2][];
      for (int m=0; m<2; m++) {
         if (myLevels[m] == null) {
            continue;
         }
         int nv = myM[m].numVertices();
         int[] base = new int[nv];
         Arrays.fill (base, -1);
         for (int v=0; v<nv; v++) {
            int lev = myLevels[m][v];
            if (myM[m].usedVtx[v] && lev != OMIT) {
               int k = Math.abs (myOps[m].inclusion (lev));
               if (k > 1) {
                  base[v] = next;
                  next += k-1;
               }
            }
         }
         myCopyBase[m] = base;
      }
      myPos = new Point3d[next];
      for (int m=0; m<2; m++) {
         MeshData M = myM[m];
         for (int v=0; v<M.numVertices(); v++) {
            myPos[M.vtxBase+v] = M.pos[v];
            if (myCopyBase[m] != null && myCopyBase[m][v] != -1) {
               int k = Math.abs (myOps[m].inclusion (myLevels[m][v]));
               for (int i=1; i<k; i++) {
                  myPos[myCopyBase[m][v]+i-1] = new Point3d (M.pos[v]);
               }
            }
         }
      }
      for (Mip mip : myMips) {
         myPos[myMipBase+mip.id] = mip.pos;
      }
   }

   /** Global id of copy i of vertex v of mesh m. */
   private int copyId (int m, int v, int i) {
      return i == 0 ? myM[m].vtxBase + v : myCopyBase[m][v] + i - 1;
   }

   // ------------------------------------------------------------------
   // Step 5: edge pieces
   // ------------------------------------------------------------------

   /**
    * Finds the faces of mesh m that are cut by dividing mips on their
    * edges or by dividing seams.
    */
   private boolean[] findCutFaces (int m) {
      MeshData M = myM[m];
      boolean[] isCut = new boolean[M.numFaces()];
      boolean[] div = myDivides[m];
      for (Mip mip : myMips) {
         if (div[mip.contour]) {
            if (mip.meshNum == m) {
               isCut[M.canonicalFace (mip.edge)] = true;
               int f = M.otherFace (mip.edge);
               if (f >= 0) {
                  isCut[f] = true;
               }
            }
         }
      }
      for (Segment seg : mySegs) {
         if (div[seg.contour]) {
            isCut[seg.face(m)] = true;
         }
      }
      return isCut;
   }

   private int[] myStarts = new int[8];
   private int[] myEnds = new int[8];
   private int myNumStarts;
   private int myNumEnds;

   private void addStart (int id) {
      if (myNumStarts == myStarts.length) {
         myStarts = Arrays.copyOf (myStarts, 2*myNumStarts);
      }
      myStarts[myNumStarts++] = id;
   }

   private void addEnd (int id) {
      if (myNumEnds == myEnds.length) {
         myEnds = Arrays.copyOf (myEnds, 2*myNumEnds);
      }
      myEnds[myNumEnds++] = id;
   }

   /**
    * Creates the pieces of every edge of mesh m adjacent to a cut face,
    * adding half-edge a-&gt;b to the canonical-side face and b-&gt;a to the
    * other.
    */
   private void addEdgePieces (int m, FaceHalfedges faceHes) {
      MeshData M = myM[m];
      OpInfo op = myOps[m];
      boolean[] isCut = myIsCut[m];
      boolean[] div = myDivides[m];
      int[] levels = myLevels[m];
      int[] start = myEdgeMipStart[m];
      int[] ids = myEdgeMipIds[m];
      for (int e=0; e<M.numEdges(); e++) {
         int he = M.edgeHe[e];
         int f = he/3;
         int f2 = M.otherFace (e);
         boolean cut1 = isCut[f];
         boolean cut2 = (f2 >= 0 && isCut[f2]);
         if (!cut1 && !cut2) {
            continue;
         }
         int t = M.tail (he);
         int h = M.head (he);
         if (levels[t] == OMIT) {
            continue;
         }
         int It = op.inclusion (levels[t]);
         int Ih = op.inclusion (levels[h]);
         int nmips = 0;
         for (int k=start[e]; k<start[e+1]; k++) {
            if (div[myMips.get(ids[k]).contour]) {
               nmips++;
            }
         }
         if (nmips == 0 && It == Ih) {
            // fast path: |I| whole pieces
            for (int i=0; i<Math.abs(It); i++) {
               int a = copyId (m, t, i);
               int b = copyId (m, h, i);
               if (It < 0) {
                  int tmp = a; a = b; b = tmp;
               }
               if (cut1) faceHes.add (f, a, b);
               if (cut2) faceHes.add (f2, b, a);
            }
            continue;
         }
         myNumStarts = 0;
         myNumEnds = 0;
         for (int i=0; i<Math.abs(It); i++) {
            if (It > 0) addStart (copyId (m, t, i));
            else addEnd (copyId (m, t, i));
         }
         for (int k=start[e]; k<start[e+1]; k++) {
            Mip mip = myMips.get(ids[k]);
            if (div[mip.contour]) {
               if (op.kappa*mip.sigma > 0) addStart (myMipBase+mip.id);
               else addEnd (myMipBase+mip.id);
            }
         }
         for (int i=0; i<Math.abs(Ih); i++) {
            if (Ih > 0) addEnd (copyId (m, h, i));
            else addStart (copyId (m, h, i));
         }
         if (myNumStarts != myNumEnds) {
            numPairUpMismatches++;
         }
         int n = Math.min (myNumStarts, myNumEnds);
         for (int i=0; i<n; i++) {
            int a = myStarts[i];
            int b = myEnds[i];
            if (cut1) faceHes.add (f, a, b);
            if (cut2) faceHes.add (f2, b, a);
         }
      }
   }

   // ------------------------------------------------------------------
   // Step 6: seam half-edges
   // ------------------------------------------------------------------

   /**
    * True if, in its face of mesh m, segment seg starts at the given mip
    * (one of its two mips), for the given kappa. With x = kappa*sigma: for
    * a mip on an edge of m, the segment starts at the mip in the edge's
    * canonical-side face iff x &lt; 0, and in the other face iff x &gt; 0;
    * for a mip on an edge of the other mesh (crossing the face of m), the
    * segment starts at the mip iff x &gt; 0 when the segment's face on the
    * other mesh is the canonical-side face of the edge, and iff x &lt; 0
    * otherwise.
    */
   private boolean seamStartsAt (Mip mip, Segment seg, int m, int kappa) {
      int x = kappa*mip.sigma;
      MeshData E = myM[mip.meshNum];
      int fcanon = E.canonicalFace (mip.edge);
      if (mip.meshNum == m) {
         return seg.face(m) == fcanon ? x < 0 : x > 0;
      }
      else {
         return seg.face(mip.meshNum) == fcanon ? x > 0 : x < 0;
      }
   }

   private void addSeamHalfedges (FaceHalfedges[] faceHes) {
      for (Segment seg : mySegs) {
         long[] added = new long[2];
         boolean[] isAdded = new boolean[2];
         for (int m=0; m<2; m++) {
            if (faceHes[m] == null || !myDivides[m][seg.contour]) {
               continue;
            }
            int face = seg.face(m);
            if (myLevels[m][myM[m].faceVtxs[3*face]] == OMIT) {
               continue;
            }
            int kappa = myOps[m].kappa;
            Mip a = myMips.get(seg.mipA);
            Mip b = myMips.get(seg.mipB);
            boolean sa = seamStartsAt (a, seg, m, kappa);
            boolean sb = seamStartsAt (b, seg, m, kappa);
            if (sa == sb) {
               numBadSeams++;
            }
            int ga = myMipBase + a.id;
            int gb = myMipBase + b.id;
            if (sa) {
               faceHes[m].add (face, ga, gb);
               added[m] = (((long)ga) << 32) | gb;
            }
            else {
               faceHes[m].add (face, gb, ga);
               added[m] = (((long)gb) << 32) | ga;
            }
            isAdded[m] = true;
         }
         if (isAdded[0] && isAdded[1] && added[0] == added[1]) {
            numSeamMismatches++;
         }
      }
   }

   // ------------------------------------------------------------------
   // Step 7: face assembly
   // ------------------------------------------------------------------

   /**
    * Links the half-edges of each cut face of mesh m into loops, classifies
    * them, and adds their edges to the triangulator's edge set.
    */
   private FaceLoops[] assembleFaces (
      int m, FaceHalfedges faceHes, Polygon3dTriangulator triangulator) {
      MeshData M = myM[m];
      FaceLoops[] loops = new FaceLoops[M.numFaces()];
      for (int f=0; f<M.numFaces(); f++) {
         int cnt = faceHes.myCounts[f];
         if (!myIsCut[m][f] || cnt == 0) {
            continue;
         }
         ArrayList<int[]> faceLoops =
            linkLoops (Arrays.copyOf (faceHes.myLists[f], cnt));
         for (int[] loop : faceLoops) {
            triangulator.addLoopEdges (loop);
         }
         loops[f] = classifyLoops (m, f, faceLoops);
      }
      return loops;
   }

   /**
    * Links directed half-edges into loops by matching each half-edge's end
    * to the start of another. Each vertex should have exactly one outgoing
    * and one incoming half-edge; violations are counted, and handled by
    * arbitrary matching or by leaving a chain open.
    */
   private ArrayList<int[]> linkLoops (long[] hes) {
      Arrays.sort (hes);
      int n = hes.length;
      for (int i=1; i<n; i++) {
         if (heStart(hes[i]) == heStart(hes[i-1])) {
            numBadDegrees++;
         }
      }
      boolean[] used = new boolean[n];
      ArrayList<int[]> loops = new ArrayList<>();
      int[] buf = new int[n];
      for (int i0=0; i0<n; i0++) {
         if (used[i0]) {
            continue;
         }
         int len = 0;
         int first = heStart (hes[i0]);
         int cur = i0;
         while (true) {
            used[cur] = true;
            buf[len++] = heStart (hes[cur]);
            int end = heEnd (hes[cur]);
            if (end == first) {
               break;
            }
            int next = findUnused (hes, used, end);
            if (next == -1) {
               numBadDegrees++;
               break;
            }
            cur = next;
         }
         loops.add (Arrays.copyOf (buf, len));
      }
      return loops;
   }

   /**
    * Finds an unused half-edge starting at {@code start} in the sorted
    * array {@code hes}, or -1.
    */
   private static int findUnused (long[] hes, boolean[] used, int start) {
      int lo = 0;
      int hi = hes.length;
      while (lo < hi) {
         int mid = (lo+hi) >>> 1;
         if (heStart(hes[mid]) < start) {
            lo = mid+1;
         }
         else {
            hi = mid;
         }
      }
      for (int i=lo; i<hes.length && heStart(hes[i]) == start; i++) {
         if (!used[i]) {
            return i;
         }
      }
      return -1;
   }

   /**
    * Classifies the loops of face f of mesh m as outer loops (positive
    * area about the output normal) or holes, and assigns each hole to the
    * smallest outer loop containing it. A wrong role or container affects
    * geometry only.
    */
   private FaceLoops classifyLoops (int m, int f, ArrayList<int[]> loops) {
      MeshData M = myM[m];
      Vector3d nrm = new Vector3d();
      M.faceNormal (nrm, f);
      if (myOps[m].flip) {
         nrm.negate();
      }
      FaceLoops fl = new FaceLoops();
      // local origin at the first face vertex
      fl.frame = new RigidTransform3d();
      Polygon3dTriangulator.computePlaneFrame (
         fl.frame, nrm, M.pos[M.faceVtxs[3*f]]);
      if (loops.size() == 1) {
         int[] loop = loops.get(0);
         if (signedArea (loop, fl.frame) >= 0) {
            fl.outers.add (loop);
            fl.holes.add (null);
         }
         else {
            fl.orphans = new ArrayList<>();
            fl.orphans.add (loop);
         }
         return fl;
      }
      ArrayList<int[]> holes = new ArrayList<>();
      ArrayList<Double> outerAreas = new ArrayList<>();
      for (int[] loop : loops) {
         double a = signedArea (loop, fl.frame);
         if (a >= 0) {
            fl.outers.add (loop);
            fl.holes.add (null);
            outerAreas.add (a);
         }
         else {
            holes.add (loop);
         }
      }
      for (int[] hole : holes) {
         int k = -1;
         if (!isZeroArea (hole, fl.frame)) {
            k = findContainer (hole, fl, outerAreas);
         }
         if (k == -1) {
            if (fl.orphans == null) {
               fl.orphans = new ArrayList<>();
            }
            fl.orphans.add (hole);
         }
         else {
            if (fl.holes.get(k) == null) {
               fl.holes.set (k, new ArrayList<int[]>());
            }
            fl.holes.get(k).add (hole);
         }
      }
      return fl;
   }

   /**
    * Returns the index of the smallest outer loop strictly containing a
    * vertex of the hole, ignoring vertices within the position tolerance of
    * the loop's boundary; if all vertices are that close to the boundaries
    * (such as for a hole coinciding with its outer loop), the hole's
    * centroid is tested instead. Returns -1 if there is no containing loop:
    * holes outside every outer loop, like (numerically) zero-area holes,
    * are left as orphans, since bridging them to an outer loop can create
    * overlapping triangles.
    */
   private int findContainer (
      int[] hole, FaceLoops fl, ArrayList<Double> outerAreas) {
      RigidTransform3d frame = fl.frame;
      for (int id : hole) {
         int k = smallestContainer (
            planeX (frame, myPos[id]), planeY (frame, myPos[id]),
            fl, outerAreas,
            /*checkBoundary=*/true);
         if (k != -1) {
            return k;
         }
      }
      // area centroid of the hole, whose area is not zero
      double cx = 0, cy = 0, a = 0;
      int n = hole.length;
      for (int i=0; i<n; i++) {
         Point3d p0 = myPos[hole[i]];
         Point3d p1 = myPos[hole[(i+1)%n]];
         double x0 = planeX (frame, p0), y0 = planeY (frame, p0);
         double x1 = planeX (frame, p1), y1 = planeY (frame, p1);
         double c = x0*y1 - x1*y0;
         a += c;
         cx += (x0+x1)*c;
         cy += (y0+y1)*c;
      }
      if (a == 0) {
         return -1;
      }
      return smallestContainer (
         cx/(3*a), cy/(3*a), fl, outerAreas, /*checkBoundary=*/false);
   }

   /**
    * Returns the index of the smallest outer loop containing (px, py), or
    * -1. If {@code checkBoundary} is true, loops whose boundary is within
    * the position tolerance of the point are ignored.
    */
   private int smallestContainer (
      double px, double py, FaceLoops fl, ArrayList<Double> outerAreas,
      boolean checkBoundary) {
      int best = -1;
      for (int k=0; k<fl.outers.size(); k++) {
         int[] outer = fl.outers.get(k);
         if ((best == -1 || outerAreas.get(k) < outerAreas.get(best)) &&
             pointInPolygon (px, py, outer, fl.frame) &&
             (!checkBoundary ||
              distanceToPolygon (px, py, outer, fl.frame) > myPositionTol)) {
            best = k;
         }
      }
      return best;
   }

   /**
    * True if the area of a loop is zero within the position tolerance
    * (times its perimeter) or the round-off error of its computation.
    */
   private boolean isZeroArea (int[] loop, RigidTransform3d frame) {
      double a = 0;
      double abs = 0;
      int n = loop.length;
      for (int k=0; k<n; k++) {
         Point3d p0 = myPos[loop[k]];
         Point3d p1 = myPos[loop[(k+1)%n]];
         double c0 = planeX (frame, p0)*planeY (frame, p1);
         double c1 = planeX (frame, p1)*planeY (frame, p0);
         a += c0 - c1;
         abs += Math.abs(c0) + Math.abs(c1);
      }
      a = Math.abs(a)/2;
      return (a <= myPositionTol*perimeter (loop) ||
              a <= 8*n*Math.ulp(1.0)*abs);
   }

   private double perimeter (int[] loop) {
      double len = 0;
      int n = loop.length;
      for (int k=0; k<n; k++) {
         len += myPos[loop[k]].distance (myPos[loop[(k+1)%n]]);
      }
      return len;
   }

   private double distanceToPolygon (
      double px, double py, int[] loop, RigidTransform3d frame) {
      double dmin = Double.POSITIVE_INFINITY;
      int n = loop.length;
      for (int k=0; k<n; k++) {
         Point3d pa = myPos[loop[k]];
         double ax = planeX (frame, pa), ay = planeY (frame, pa);
         int kn = (k+1)%n;
         Point3d pb = myPos[loop[kn]];
         double bx = planeX (frame, pb), by = planeY (frame, pb);
         double ux = bx-ax, uy = by-ay;
         double l2 = ux*ux + uy*uy;
         double t = l2 > 0 ? ((px-ax)*ux + (py-ay)*uy)/l2 : 0;
         t = Math.max (0, Math.min (1, t));
         double dx = ax + t*ux - px, dy = ay + t*uy - py;
         dmin = Math.min (dmin, Math.sqrt (dx*dx + dy*dy));
      }
      return dmin;
   }

   /**
    * Returns the x coordinate of a point in the plane frame of a face.
    */
   private static double planeX (RigidTransform3d frame, Point3d p) {
      RotationMatrix3d R = frame.R;
      Vector3d o = frame.p;
      return R.m00*(p.x-o.x) + R.m10*(p.y-o.y) + R.m20*(p.z-o.z);
   }

   /**
    * Returns the y coordinate of a point in the plane frame of a face.
    */
   private static double planeY (RigidTransform3d frame, Point3d p) {
      RotationMatrix3d R = frame.R;
      Vector3d o = frame.p;
      return R.m01*(p.x-o.x) + R.m11*(p.y-o.y) + R.m21*(p.z-o.z);
   }

   private double signedArea (int[] loop, RigidTransform3d frame) {
      double a = 0;
      int n = loop.length;
      for (int k=0; k<n; k++) {
         Point3d p0 = myPos[loop[k]];
         Point3d p1 = myPos[loop[(k+1)%n]];
         a += (planeX (frame, p0)*planeY (frame, p1) -
               planeX (frame, p1)*planeY (frame, p0));
      }
      return a/2;
   }

   private boolean pointInPolygon (
      double px, double py, int[] loop, RigidTransform3d frame) {
      boolean inside = false;
      int n = loop.length;
      for (int k=0, j=n-1; k<n; j=k++) {
         Point3d pk = myPos[loop[k]], pj = myPos[loop[j]];
         double xk = planeX (frame, pk), yk = planeY (frame, pk);
         double xj = planeX (frame, pj), yj = planeY (frame, pj);
         if ((yk > py) != (yj > py) &&
             px < (xj-xk)*(py-yk)/(yj-yk) + xk) {
            inside = !inside;
         }
      }
      return inside;
   }

   // ------------------------------------------------------------------
   // Step 8: triangulation
   // ------------------------------------------------------------------

   /**
    * Emits the output triangles of mesh m: whole faces |I| times, and the
    * triangulated loops of cut faces.
    */
   private void emitFaces (
      int m, FaceLoops[] faceLoops, Polygon3dTriangulator triangulator,
      ArrayList<int[]> tris) {
      MeshData M = myM[m];
      OpInfo op = myOps[m];
      int[] levels = myLevels[m];
      for (int f=0; f<M.numFaces(); f++) {
         if (!myIsCut[m][f]) {
            int v0 = M.faceVtxs[3*f];
            int v1 = M.faceVtxs[3*f+1];
            int v2 = M.faceVtxs[3*f+2];
            if (levels[v0] == OMIT) {
               continue;
            }
            int I = op.inclusion (levels[v0]);
            for (int i=0; i<Math.abs(I); i++) {
               int a = copyId (m, v0, i);
               int b = copyId (m, v1, i);
               int c = copyId (m, v2, i);
               tris.add (I > 0 ? new int[] {a, b, c} : new int[] {a, c, b});
            }
            continue;
         }
         FaceLoops fl = faceLoops[f];
         if (fl == null) {
            continue;
         }
         for (int k=0; k<fl.outers.size(); k++) {
            int[] outer = fl.outers.get(k);
            ArrayList<int[]> holes = fl.holes.get(k);
            if (outer.length == 3 && holes == null) {
               tris.add (outer);
            }
            else {
               triangulator.triangulate (tris, myPos, outer, holes, fl.frame);
            }
         }
         if (fl.orphans != null) {
            for (int[] loop : fl.orphans) {
               int n = loop.length;
               int[] rev = new int[n];
               for (int i=0; i<n; i++) {
                  rev[i] = loop[n-1-i];
               }
               int t0 = tris.size();
               triangulator.triangulate (tris, myPos, rev, null, fl.frame);
               for (int t=t0; t<tris.size(); t++) {
                  int[] tri = tris.get(t);
                  int tmp = tri[1]; tri[1] = tri[2]; tri[2] = tmp;
               }
            }
         }
      }
   }

   // ------------------------------------------------------------------
   // Invariants
   // ------------------------------------------------------------------

   /**
    * Counts directed edges of {@code tris} that do not have a distinct
    * opposite edge, treating directed edges as a multiset.
    */
   static int countUnpairedEdges (ArrayList<int[]> tris) {
      LongHashMap<int[]> counts = new LongHashMap<>();
      for (int[] tri : tris) {
         for (int k=0; k<3; k++) {
            int a = tri[k];
            int b = tri[(k+1)%3];
            long key = Polygon3dTriangulator.edgeKey (a, b);
            int[] cnt = counts.get (key);
            if (cnt == null) {
               cnt = new int[1];
               counts.put (key, cnt);
            }
            cnt[0] += (a < b ? 1 : -1);
         }
      }
      int n = 0;
      for (long key : counts.keys()) {
         n += Math.abs (counts.get(key)[0]);
      }
      return n;
   }
}
