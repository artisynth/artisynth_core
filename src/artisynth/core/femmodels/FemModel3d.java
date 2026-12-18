/**
 * Copyright (c) 2014, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.femmodels;

import maspack.concurrency.ParallelLoop;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import artisynth.core.femmodels.FemElement.ElementClass;
import artisynth.core.fields.ScalarNodalField;
import artisynth.core.materials.FemMaterial;
import artisynth.core.materials.IncompressibleMaterialBase;
import artisynth.core.materials.IncompressibleMaterialBase.BulkPotential;
import artisynth.core.materials.MaterialStateObject;
import artisynth.core.mechmodels.BodyConnector;
import artisynth.core.mechmodels.Collidable;
import artisynth.core.mechmodels.ConnectableBody;
import artisynth.core.mechmodels.DynamicAttachment;
import artisynth.core.mechmodels.DynamicAttachmentComp;
import artisynth.core.mechmodels.DynamicAttachmentWorker;
import artisynth.core.mechmodels.DynamicComponent;
import artisynth.core.mechmodels.Frame;
import artisynth.core.mechmodels.HasAttachments;
import artisynth.core.mechmodels.HasSurfaceMesh;
import artisynth.core.mechmodels.MechSystemBase;
import artisynth.core.mechmodels.MeshComponent;
import artisynth.core.mechmodels.MeshComponentList;
import artisynth.core.mechmodels.Point;
import artisynth.core.mechmodels.PointAttachable;
import artisynth.core.mechmodels.PointAttachment;
import artisynth.core.mechmodels.PointList;
import artisynth.core.mechmodels.PointParticleAttachment;
import artisynth.core.modelbase.ComponentChangeEvent;
import artisynth.core.modelbase.ComponentChangeEvent.Code;
import artisynth.core.modelbase.ComponentList;
import artisynth.core.modelbase.ComponentUtils;
import artisynth.core.modelbase.CompositeComponent;
import artisynth.core.modelbase.CopyableComponent;
import artisynth.core.modelbase.DynamicActivityChangeEvent;
import artisynth.core.modelbase.FieldComponent;
import artisynth.core.modelbase.HasNumericState;
import artisynth.core.modelbase.ModelComponent;
import artisynth.core.modelbase.ModelComponentBase;
import artisynth.core.modelbase.RenderableComponentList;
import artisynth.core.modelbase.ScalarFieldComponent;
import artisynth.core.modelbase.StepAdjustment;
import artisynth.core.modelbase.StructureChangeEvent;
import artisynth.core.modelbase.TransformGeometryContext;
import artisynth.core.modelbase.TransformableGeometry;
import artisynth.core.util.ArtisynthIO;
import artisynth.core.util.IntegerToken;
import artisynth.core.util.ScalableUnits;
import artisynth.core.util.ScanToken;
import artisynth.core.util.StringToken;
import maspack.geometry.AABBTree;
import maspack.geometry.BVFeatureQuery;
import maspack.geometry.BVNode;
import maspack.geometry.BVTree;
import maspack.geometry.Boundable;
import maspack.geometry.Face;
import maspack.geometry.GeometryTransformer;
import maspack.geometry.MeshBase;
import maspack.geometry.PolygonalMesh;
import maspack.geometry.Vertex3d;
import maspack.matrix.AffineTransform3dBase;
import maspack.matrix.DenseMatrix;
import maspack.matrix.EigenDecomposition;
import maspack.matrix.Matrix;
import maspack.matrix.Matrix3d;
import maspack.matrix.Matrix3x1Block;
import maspack.matrix.Matrix3x3Block;
import maspack.matrix.Matrix3x6Block;
import maspack.matrix.Matrix6d;
import maspack.matrix.Matrix6dBlock;
import maspack.matrix.Matrix6x3Block;
import maspack.matrix.MatrixBlock;
import maspack.matrix.MatrixNd;
import maspack.matrix.NumericalException;
import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.RotationMatrix3d;
import maspack.matrix.SparseBlockMatrix;
import maspack.matrix.SparseNumberedBlockMatrix;
import maspack.matrix.SymmetricMatrix3d;
import maspack.matrix.Vector2d;
import maspack.matrix.Vector3d;
import maspack.matrix.VectorNd;
import maspack.matrix.VectorNi;
import maspack.properties.PropertyList;
import maspack.properties.PropertyMode;
import maspack.properties.PropertyUtils;
import maspack.render.RenderList;
import maspack.render.Renderable;
import maspack.render.Renderer;
import maspack.render.Renderer.DrawMode;
import maspack.render.color.ColorMapBase;
import maspack.render.color.HueColorMap;
import maspack.spatialmotion.SpatialInertia;
import maspack.spatialmotion.Twist;
import maspack.spatialmotion.Wrench;
import maspack.util.ArraySupport;
import maspack.util.DataBuffer;
import maspack.util.DoubleHolder;
import maspack.util.DoubleInterval;
import maspack.util.EnumRange;
import maspack.util.FunctionTimer;
import maspack.util.IndentingPrintWriter;
import maspack.util.InternalErrorException;
import maspack.util.NumberFormat;
import maspack.util.Range;
import maspack.util.ReaderTokenizer;
import maspack.util.TestException;

public class FemModel3d extends FemModel
implements TransformableGeometry, ScalableUnits, Collidable,
CopyableComponent, HasNumericState, HasSurfaceMesh,
PointAttachable, ConnectableBody {

   boolean debug = false;

   protected FemModelFrame myFrame;
   protected FrameFem3dConstraint myFrameConstraint;
   protected boolean myFrameRelativeP;
   public static boolean useFrameRelativeCouplingMasses = false;
   protected boolean profileStressAndStiffness = false;

   /**
    * Enables multi-threaded computation of element stresses and stiffnesses
    * in {@link #updateStressAndStiffness()}, along with multi-threaded node
    * loops for clearing and transposing stiffness blocks and for assembling
    * them into the solve matrix (e.g., {@link #addPosJacobian} and {@link
    * #addVelJacobian}). The number of threads is controlled by {@link
    * ParallelLoop#setNumThreads}.
    *
    * <p>Element stresses and stiffnesses, for both volumetric and shell
    * elements, are computed using an element block coloring (see {@link
    * #getElementColoring}): elements are grouped into blocks, and blocks of
    * the same color share no nodes. Colors are processed in sequence and the
    * blocks of each color in parallel, so that nodal forces, stresses and
    * stiffness blocks can be accumulated without locking. Temporary storage
    * and element condition information are kept in per-thread {@link
    * StressScratch} objects; code called from the element loop must not
    * write to shared data, such as the static data shared by all elements of
    * a given class. Since neither the decision to use the colored loop nor
    * its accumulation order depends on the number of threads, results are
    * bitwise identical for any number of threads, although they differ at
    * roundoff from those of the serial loop.
    *
    * <p>The colored loop is used only if all the materials involved
    * (element and model materials, augmenting materials supplied by material
    * bundles, and auxiliary muscle materials) are thread safe (see {@link
    * FemMaterial#isThreadSafe}), and if there is enough estimated work (see
    * {@link #estimateElementWork}); otherwise, the elements are processed
    * serially. The result of this check is cached, along with the fields
    * bound to the materials, and is cleared by {@link
    * #clearCachedMaterialData} whenever a material or the model structure
    * changes. Before each parallel loop, the bound fields are prepared using
    * {@link FieldComponent#updateForConcurrentAccess}.
    *
    * <p>The same colored loop is used by {@link #updateStress}, which
    * computes the stresses without the stiffness; since the work per element
    * is then much smaller, the work estimate depends on whether the
    * stiffness is computed.
    */
   public static boolean useParallelAssembly = true;
   // if non-null, accumulates timing (in nsec) for phases of
   // updateStressAndStiffness(): volume update, volumetric and shell
   // elements, and transposed stiffness fill
   public static long[] phaseTimes = null;
   // minimum number of nodes processed by each thread in node loops
   protected static int NODE_CHUNK_SIZE = 256;
   protected boolean attachFrameToAllNodes = true;

   protected PointList<FemNode3d> myNodes;
   protected ArrayList<BodyConnector> myConnectors;

   public static boolean DEFAULT_ABORT_ON_INVERTED_ELEMENTS = true;
   public static boolean abortOnInvertedElems = false;
   public static boolean checkTangentStability = false;
   public static boolean noIncompressStiffnessDamping = false;
   public static boolean useNodalMassWeights = false;
   // if the minimum real detJ for all elements is <= this number,
   // then request a step size reduction:
   public static double detJStepReductionLimit = 0.01;
   // This will disable detJ step reduction:
   // public static double detJStepReductionLimit = -Double.MAX_VALUE;

   // fraction of element mass that should be added to the FemFrame
   // when operating in frame-relative mode
   public static double frameMassFraction = 0.0;

   protected boolean myAbortOnInvertedElems = abortOnInvertedElems;
   protected boolean myWarnOnInvertedElems = true;
   protected boolean myCheckForInvertedElems = true;

   protected FunctionTimer timer = new FunctionTimer();

   protected void timerStart() {
      timer.start();
   }

   protected void timerStop(String msg) {
      timer.stop();
      System.out.println(msg + ": " + timer.result(1));
   }

   protected FemElement3dList<FemElement3d> myElements;
   protected FemElement3dList<ShellElement3d> myShellElements;
   // list of all elements, created on demand
   protected ArrayList<FemElement3dBase> myAllElements;
   protected AuxMaterialBundleList myAuxiliaryMaterialList;
   protected MaterialBundleList myMaterialBundles;

   private double myIncompCompliance = 0;
   public static IncompMethod DEFAULT_HARD_INCOMP = IncompMethod.OFF;
   private IncompMethod myHardIncompMethod = DEFAULT_HARD_INCOMP;
   private boolean myHardIncompMethodValidP = false;
   public static IncompMethod DEFAULT_SOFT_INCOMP = IncompMethod.AUTO;
   private IncompMethod mySoftIncompMethod = DEFAULT_SOFT_INCOMP;
   private boolean mySoftIncompMethodValidP = false;

   // extra blocks in the solve matrix for soft nodel incomp stiffness;
   // needed for soft nodal incompressibility
   protected boolean myNodalIncompBlocksAllocatedP = false;
   // incompressibility constraints attached to each FemNodeNeighbour;
   // needed for hard and soft nodal incompressibility
   protected boolean myNodalIncompConstraintsAllocatedP = false;
   protected boolean myHardIncompConfigValidP = false;
   protected boolean myNodalRestVolumesValidP = false;
   // controls how often hard incomp data is updated; not currently used:
   private double myHardIncompUpdateTime = -1;

   // total number of incompressibility constraints (GT.colSize(), not blocks)
   private int myNumIncompressConstraints = 0;

   private VectorNd myDg = null;
   private VectorNd myIncompressLambda = new VectorNd();

   // keep track of the number of tet, hex, and quadratic elements
   private int myNumTetElements = 0;
   private int myNumHexElements = 0;
   private int myNumNodalMappedElements = 0;
   private int myNumNodalInterpolatedElements = 0;
   private int myNumQuadraticElements = 0;

   protected double myMinDetJ; // used to record inverted elements
   protected FemElement3dBase myMinDetJElement = null; // elem with "worst" DetJ
   protected int myNumInverted = 0; // used to tally number of inverted elements

   static public boolean DEFAULT_GROUNDED = false;
   boolean myGroundedP = DEFAULT_GROUNDED;

   private static double DEFAULT_ELEMENT_WIDGET_SIZE = 0.0;
   private double myElementWidgetSize = DEFAULT_ELEMENT_WIDGET_SIZE;
   PropertyMode myElementWidgetSizeMode = PropertyMode.Inherited;

   protected static double DEFAULT_DIRECTOR_RENDER_LEN = 0.0;
   protected double myDirectorRenderLen = DEFAULT_DIRECTOR_RENDER_LEN;

   protected static final Collidability DEFAULT_COLLIDABILITY =
      Collidability.ALL;   
   protected Collidability myCollidability = DEFAULT_COLLIDABILITY;

   protected static boolean DEFAULT_USE_CONSISTENT_MASS = false;
   protected boolean myUseConsistentMass = DEFAULT_USE_CONSISTENT_MASS;

   // maximum number of pressure DOFs that can occur in an element
   private static int MAX_PRESSURE_VALS = 8;
   // maximum number of nodes for elements associated with nodal
   // incompressibility
   private static int MAX_NODAL_INCOMP_NODES = 8;

   // temp space for computing pressures and average detF
   protected VectorNd myPressures = new VectorNd(MAX_PRESSURE_VALS);
   protected VectorNd myAvgDetFs = new VectorNd(MAX_PRESSURE_VALS);
   protected MatrixNd myRinv = new MatrixNd();
   // temp space for computing pressure stiffness
   protected double[] myKp = new double[MAX_PRESSURE_VALS];
   // temp space for computing nodal incompressibility constraints
   protected Vector3d[] myNodalConstraints = new Vector3d[MAX_NODAL_INCOMP_NODES];
   // temp for computing element-wise linear stiffness strain
   protected SymmetricMatrix3d myEps = new SymmetricMatrix3d();

   /**
    * Scratch storage used when computing element stresses and stiffnesses,
    * allowing the computation to be done in multiple threads, each of which
    * uses its own scratch object. Also records element condition information
    * (minimum detJ and number of inverted elements), which is later merged
    * into the model.
    */
   protected static class StressScratch {
      VectorNd pressures;
      VectorNd avgDetFs;
      MatrixNd Rinv;
      Vector3d[] nodalConstraints;
      Vector3d[] GNx = new Vector3d[0];

      double minDetJ = Double.MAX_VALUE;
      FemElement3dBase minDetJElement = null;
      int numInverted = 0;

      StressScratch () {
         pressures = new VectorNd(MAX_PRESSURE_VALS);
         avgDetFs = new VectorNd(MAX_PRESSURE_VALS);
         Rinv = new MatrixNd();
         nodalConstraints = new Vector3d[MAX_NODAL_INCOMP_NODES];
         for (int i=0; i<nodalConstraints.length; i++) {
            nodalConstraints[i] = new Vector3d();
         }
      }

      StressScratch (
         VectorNd pressures, VectorNd avgDetFs, MatrixNd Rinv,
         Vector3d[] nodalConstraints) {
         this.pressures = pressures;
         this.avgDetFs = avgDetFs;
         this.Rinv = Rinv;
         this.nodalConstraints = nodalConstraints;
      }

      /**
       * Returns storage for shape function gradients for n nodes.
       */
      Vector3d[] getGNx (int n) {
         if (GNx.length < n) {
            Vector3d[] newGNx = new Vector3d[n];
            for (int i=0; i<n; i++) {
               newGNx[i] = (i < GNx.length ? GNx[i] : new Vector3d());
            }
            GNx = newGNx;
         }
         return GNx;
      }

      void clearConditionInfo() {
         minDetJ = Double.MAX_VALUE;
         minDetJElement = null;
         numInverted = 0;
      }

      boolean checkElementCondition (
         FemElement3dBase e, double detJ, boolean recordInversion) {
         if (detJ < minDetJ) {
            minDetJ = detJ;
            minDetJElement = e;
         }
         if (detJ <= 0 && recordInversion) {
            e.setInverted(true);
            numInverted++;
            return false;
         }
         else {
            return true;
         }
      }
   }

   // scratch storage for serial stress computation, which uses the model's
   // own temp storage
   protected StressScratch mySerialScratch = null;
   /**
    * Block coloring of the volumetric and shell elements. The elements are
    * divided into blocks, and the blocks are colored so that blocks of the
    * same color share no nodes. Elements are identified by their index in a
    * combined ordering in which the volumetric elements are followed by the
    * shell elements (see {@link #getColoredElement}). For each color, {@code
    * elems[c]} gives the indices of the elements in all its blocks
    * (concatenated), and {@code offs[c]} gives the offsets of each block
    * within {@code elems[c]}.
    */
   protected static class ElementColoring {
      int[][] elems;
      int[][] offs;
      boolean spatialOrder;
      int numElems;     // total number of elements
      int numVolElems;  // number of volumetric elements
      int numBlocks;
      int blockSize;

      int numColors() {
         return elems.length;
      }

      int numBlocks (int c) {
         return offs[c].length-1;
      }
   }

   // element block coloring for parallel stress computation
   protected ElementColoring myElementColoring = null;
   // maximum number of elements in each block used for element coloring
   protected static int ELEM_BLOCK_SIZE = 64;
   // the block size is reduced until there are at least this many blocks
   // per color (on average), to provide enough parallel work
   protected static int MIN_BLOCKS_PER_COLOR = 16;
   // Minimum estimated work (see estimateElementWork()) for each chunk of
   // elements processed by a single thread. One work unit corresponds to
   // roughly 0.01-0.03 usec. Elements are processed in parallel only if the
   // work per color is at least twice this; the value was chosen from
   // benchmarks near the break-even point.
   protected static double ELEM_CHUNK_WORK = 2000;
   // Minimum total estimated work for the colored (parallel) element loop.
   // Below this, fixed per-color overheads outweigh any parallel speedup.
   protected static double MIN_PARALLEL_ELEM_WORK = 100000;
   // minimum number of elements for each chunk, computed from
   // ELEM_CHUNK_WORK and the average element work
   protected int myElemChunkSize = 1;
   // minimum number of elements per chunk when computing element volumes
   protected static int VOLUME_CHUNK_SIZE = 256;
   // true if element stresses were computed in parallel on the last call to
   // updateStressAndStiffness()
   protected boolean myElementStressParallelP = false;
   // cached results of checkElementMaterials(), including the fields that
   // must be prepared for concurrent access and the estimated element work.
   // Cleared by clearCachedMaterialData().
   protected boolean myParallelCheckValid = false;
   // true if all materials are thread safe
   private boolean myMaterialsThreadSafe = false;
   // fields bound to the materials
   private FieldComponent[] myParallelFields = null;
   // estimated total element work with and without stiffness computation
   private double myStiffnessWork = 0;
   private double myStressWork = 0;

   // protected ArrayList<FemSurface> myEmbeddedSurfaces;
   protected MeshComponentList<FemMeshComp> myMeshList;
   protected RenderableComponentList<FemCutPlane> myCutPlanes;
   protected ComponentList<FieldComponent> myFieldList;
   protected RenderableComponentList<FemAttachedFrame> myAttachedFrames;

   HashMap<FemElement3d,int[]> ansysElemProps = new HashMap<FemElement3d,int[]>();

   protected ColorMapBase myColorMap;
   protected PropertyMode myColorMapMode = PropertyMode.Inherited;

   static float[] myInvertedColor = new float[] { 1f, 0f, 0f};

   public static PropertyList myProps =
      new PropertyList(FemModel3d.class, FemModel.class);

   static {
      myProps.add (
         "axisLength * *", "length of rendered frame axes", 0);
      myProps.add (
         "frameRelative isFrameRelative",
         "compute displacements with respect to the coordinate frame",
         false);
      myProps.add (
         "grounded isGrounded", 
         "true if body is classified as attached to ground",
         DEFAULT_GROUNDED);
      myProps.add(
         "incompressible",
         "Enforce incompressibility using constraints", DEFAULT_HARD_INCOMP);
      myProps.add(
         "softIncompMethod", "method of enforcing soft incompressibility",
         DEFAULT_SOFT_INCOMP);
      myProps.add(
         "incompCompliance",
         "Compliance for incompressibilty constraints", 0, "[0,inf]");
      myProps.addInheritable(
         "elementWidgetSize:Inherited",
         "size of rendered widget in each element's center",
         DEFAULT_ELEMENT_WIDGET_SIZE, "[0,1]");
      myProps.addInheritable("colorMap:Inherited", "color map for stress/strain", 
         createDefaultColorMap(), "CE");
      myProps.add (
         "collidable", 
         "sets the collidability of the FEM", DEFAULT_COLLIDABILITY);
      myProps.add (
         "directorRenderLen", "length of line used to render directors",
         DEFAULT_DIRECTOR_RENDER_LEN);
      myProps.add (
         "useConsistentMass",
         "use consistent mass matrix and gravity loadings", 
         DEFAULT_USE_CONSISTENT_MASS);
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   /* --- Property Methods --- */

   public double getAxisLength() {
      return myFrame.getAxisLength();
   }

   public void setAxisLength (double len) {
      myFrame.setAxisLength (len);
   }

   public boolean isFrameRelative() {
      return myFrameRelativeP;
   }

   /**
    * XXX sets or clears the attachment of the FEM frame to control whether it
    * will appear "attached" when the system collects and arranges th dynamic
    * components. Setting the attachment is done using a stub component that is
    * not actually used.
    */
   private void setFrameAttached (boolean attached) {
      if (attached) {
         myFrame.setAttached (new FrameFem3dAttachment());
      }
      else {
         myFrame.setAttached (null);
      }
   }

   public void setFrameRelative (boolean enable) {
      if (myFrameRelativeP != enable) {
         myFrameRelativeP = enable;
         if (enable) {
            System.out.println ("Frame relative ENABLED");
         }
         setFrameAttached (!enable);
         if (myFrameConstraint == null) {
            // need to attach the frame to the FEM
            attachFrame (myFrame.getPose());
         }
         if (enable) {
            for (int i=0; i<myNodes.size(); i++) {
               FemNode3d node = myNodes.get(i);
               node.setFrameNode (new FrameNode3d (node, myFrame));
            }
         }
         else {
            for (int i=0; i<myNodes.size(); i++) {
               myNodes.get(i).setFrameNode (null);
            }
         }
         notifyStructureChanged(this);
      }
   }

   public void setElementWidgetSize(double size) {
      myElementWidgetSize = size;
      myElementWidgetSizeMode =
         PropertyUtils.propagateValue(
            this, "elementWidgetSize",
            myElementWidgetSize, myElementWidgetSizeMode);
   }

   public double getElementWidgetSize() {
      return myElementWidgetSize;
   }

   public void setElementWidgetSizeMode(PropertyMode mode) {
      myElementWidgetSizeMode =
         PropertyUtils.setModeAndUpdate(
            this, "elementWidgetSize", myElementWidgetSizeMode, mode);
   }

   public PropertyMode getElementWidgetSizeMode() {
      return myElementWidgetSizeMode;
   }

   public IncompMethod getIncompressible() {
      return getHardIncompMethod();
   }

   private boolean softNodalIncompressAllowed() {
      int numAllowedElements = numTetElements() + numNodalMappedElements() 
         + numNodalInterpolatedElements();
      return ( myMaterial.isIncompressible() && 
         numAllowedElements == myElements.size());
   }

   private boolean hardNodalIncompressAllowed() {
      int numAllowedElements = numTetElements() + numNodalMappedElements() 
      + numNodalInterpolatedElements();
      return (numAllowedElements == myElements.size());
   }

   public IncompMethod getHardIncompMethod() {
      if (!myHardIncompMethodValidP) {
         if (!hardNodalIncompressAllowed() &&
            (myHardIncompMethod == IncompMethod.NODAL ||
            myHardIncompMethod == IncompMethod.AUTO ||
            myHardIncompMethod == IncompMethod.ON)) {
            myHardIncompMethod = IncompMethod.ELEMENT;
         }
         else if (myHardIncompMethod == IncompMethod.AUTO ||
            myHardIncompMethod == IncompMethod.ON) {
            if (myElements.size() > numActiveNodes()) {
               myHardIncompMethod = IncompMethod.NODAL;
            }
            else {
               myHardIncompMethod = IncompMethod.ELEMENT;
            }
         }
         myHardIncompMethodValidP = true;
      }
      return myHardIncompMethod;
   }

   public void setIncompressible(IncompMethod method) {
      if (method == IncompMethod.FULL) {
         throw new IllegalArgumentException(
            "Unsupported method: " + method);
      }
      if (myHardIncompMethod != method) {
         myHardIncompMethod = method;
         myHardIncompConfigValidP = false;
         myHardIncompMethodValidP = false;
         // send change event because constraint force state changes
         notifyParentOfChange (new DynamicActivityChangeEvent(this));
      }
   }

   public Range getIncompressibleRange() {
      return new EnumRange<IncompMethod>(
         IncompMethod.class, new IncompMethod[] {
                                                 IncompMethod.NODAL,
                                                 IncompMethod.ELEMENT,
                                                 IncompMethod.AUTO,
                                                 IncompMethod.ON,
                                                 IncompMethod.OFF });
   }

   /**
    * Transforms a requested soft incompressible method into an allowed one.
    */
   protected IncompMethod getAllowedSoftIncompMethod (IncompMethod method) {
      if (myElements == null) {
         // can't evaluate without element information
         return method; 
      }
      if (!softNodalIncompressAllowed() &&
         (method == IncompMethod.NODAL ||
         method == IncompMethod.AUTO)) {
         method = IncompMethod.ELEMENT;
      }
      else if (mySoftIncompMethod == IncompMethod.AUTO) {
         if (myElements.size() > numActiveNodes()) {
            method = IncompMethod.NODAL;
         }
         else {
            method = IncompMethod.ELEMENT;
         }
      }
      return method;
   }

   protected void updateSoftIncompMethod () {
      setSoftIncompMethod (mySoftIncompMethod);
   }

   public void setSoftIncompMethod(IncompMethod method) {
      if (method == IncompMethod.ON) {
         method = IncompMethod.AUTO;
      }
      IncompMethod old = mySoftIncompMethod;
      // evaluate which soft incomp method is allowed
      mySoftIncompMethod = getAllowedSoftIncompMethod (method);
      if ((mySoftIncompMethod == IncompMethod.NODAL) !=
         (old == IncompMethod.NODAL)) {
         // if the method changed to or from NODAL, send a structure changed
         // event because this means that the system matrix will change
         // by adding or NODAL incompressibility blocks
         notifyStructureChanged (this);
      }
   }

   public IncompMethod getSoftIncompMethod() {
      // update allowed soft incomp method if necessary. If the method
      // has changed, we assume that the appropriate structure change
      // notification has been sent by whatever caused the change in
      // the first place.
      mySoftIncompMethod = getAllowedSoftIncompMethod (mySoftIncompMethod);
      return mySoftIncompMethod;
   }

   public Range getSoftIncompMethodRange() {
      return new EnumRange<IncompMethod>(
         IncompMethod.class, new IncompMethod[] {
                                                 IncompMethod.NODAL,
                                                 IncompMethod.ELEMENT,
                                                 IncompMethod.AUTO,
                                                 IncompMethod.FULL});
   }

   public double getIncompCompliance() {
      return myIncompCompliance;
   }

   public void setIncompCompliance(double c) {
      if (c < 0) {
         throw new IllegalArgumentException("compliance must be non-negative");
      }
      myIncompCompliance = c;
   }

   public static ColorMapBase createDefaultColorMap() {
      return new HueColorMap(0.7, 0);
   }

   public ColorMapBase getColorMap() {
      return myColorMap;
   }

   public void setColorMap(ColorMapBase colorMap) {
      myColorMap = colorMap;
      myColorMapMode =
         PropertyUtils.propagateValue(
            this, "colorMap", colorMap, myColorMapMode);
   }

   public PropertyMode getColorMapMode() {
      return myColorMapMode;
   }

   public void setColorMapMode(PropertyMode mode) {
      if (mode != myColorMapMode) {
         myColorMapMode = PropertyUtils.setModeAndUpdate(
            this, "colorMap", myColorMapMode, mode);
      }
   }

   public double getDirectorRenderLen() {
      return myDirectorRenderLen;
   }

   public void setDirectorRenderLen (double len) {
      myDirectorRenderLen = len;
   }

   @Override
   public Collidability getCollidable () {
      getSurfaceMesh(); // build surface mesh if necessary
      return myCollidability;
   }

   public void setCollidable (Collidability c) {
      if (myCollidability != c) {
         myCollidability = c;
         notifyParentOfChange (new StructureChangeEvent (this));
      }
   }

   public boolean getUseConsistentMass() {
      return myUseConsistentMass;
   }

   public void setUseConsistentMass (boolean enable) {
      if (enable != myUseConsistentMass) {
         myUseConsistentMass = enable;
         notifyStructureChanged(this);
      }
   }

   protected void setDefaultValues() {
      super.setDefaultValues();
      myElementWidgetSize = DEFAULT_ELEMENT_WIDGET_SIZE;
      myElementWidgetSizeMode = PropertyMode.Inherited;
      myHardIncompMethod = DEFAULT_HARD_INCOMP;
      mySoftIncompMethod = DEFAULT_SOFT_INCOMP;
      myColorMap = createDefaultColorMap();
      myAutoGenerateSurface = defaultAutoGenerateSurface;
   }

   /* --- Material Methods --- */
   
   public <T extends FemMaterial> void setMaterial (T mat) {
      mySoftIncompMethodValidP = false;
      super.setMaterial(mat);
      updateSoftIncompMethod();
   }

   public FemMaterial getElementMaterial (FemElement3dBase e) {
      FemMaterial mat = e.getMaterial();
      if (mat == null) {
         mat = myMaterial;
      }
      return mat;
   }

   public int updateStressStrainRenderFlags() {
      int flags = 0;
      StressStrainMeasure m = mySurfaceRendering.getStressStrainMeasure();
      if (m != null) {
         if (m.usesStress()) {
            flags |= COMPUTE_STRESS_RENDER;
         }
         if (m.usesStrain()) {
            flags |= COMPUTE_STRAIN_RENDER;
         }
         if (m.usesEnergy()) {
            flags |= COMPUTE_ENERGY_RENDER;
         }
      }
      for (FemCutPlane cutplane : myCutPlanes) {
         m = cutplane.getSurfaceRendering().getStressStrainMeasure();
         if (m != null) {
            if (m.usesStress()) {
               flags |= COMPUTE_STRESS_RENDER;
            }
            if (m.usesStrain()) {
               flags |= COMPUTE_STRAIN_RENDER;
            }
            if (m.usesEnergy()) {
               flags |= COMPUTE_ENERGY_RENDER;
            }
         }
      }
      for (FemMeshComp comp : myMeshList) {
         m = comp.getSurfaceRendering().getStressStrainMeasure();
         if (m != null) {
            if (m.usesStress()) {
               flags |= COMPUTE_STRESS_RENDER;
            }
            if (m.usesStrain()) {
               flags |= COMPUTE_STRAIN_RENDER;
            }
            if (m.usesEnergy()) {
               flags |= COMPUTE_ENERGY_RENDER;
            }
         }
      }
      int prevflags = (myComputeStressStrainFlags & COMPUTE_ANY_RENDER);
      myComputeStressStrainFlags |= flags;
      myComputeStressStrainFlags &= ~(flags^COMPUTE_ANY_RENDER);
      return flags & ~prevflags;
   }

   public FemModel3d () {
      this(null);
   }

   public FemModel3d (String name) {
      super(name);
      // XXX Big hack to preserve legacy behavior. We used to have a redundant
      // call to setDefaultValues() here. That in turn caused
      // updateSoftIncompMethod() to be called with the softIncompMethod set to
      // the default value, which tended to result in the softIncompMethod
      // being set to ELEMENT instead of the default value AUTO. We leave this
      // effect in place just to preserve legacy behavior.
      mySoftIncompMethod = DEFAULT_SOFT_INCOMP;
      updateSoftIncompMethod();
      // end legacy behavior hack
      for (int i = 0; i < MAX_NODAL_INCOMP_NODES; i++) {
         myNodalConstraints[i] = new Vector3d();
      }
      myMeshList.addFixed (createSurfaceMeshComponent());
   }

   /**
    * Creates a surface mesh component in the first location of the mesh list
    */
   protected FemMeshComp createSurfaceMeshComponent() {
      FemMeshComp surf = new FemMeshComp(this);
      surf.setName(DEFAULT_SURFACEMESH_NAME);
      // bit of a hack - set surf.surfaceRendering *as though* it
      // was inherited from the FEM model. Normal inheritance won't work
      // because FEM.surfaceRendering is not explicitly set.
      surf.setSurfaceRenderingMode(PropertyMode.Inactive);
      surf.setSurfaceRendering(getSurfaceRendering());
      surf.setSurfaceRenderingMode(PropertyMode.Inherited);
      surf.markSurfaceMesh(true);
      surf.setCollidable (Collidability.EXTERNAL);
      return surf;
   }      

   protected void initializeChildComponents() {
      myFrame = new FemModelFrame ("frame");
      setFrameAttached (true);
      myNodes = new PointList<FemNode3d>(FemNode3d.class, "nodes", "n");
      myElements = new FemElement3dList<FemElement3d> (
         FemElement3d.class, "elements", "e");
      myShellElements = new FemElement3dList<ShellElement3d> (
         ShellElement3d.class, "shellElements", "s");
      myAuxiliaryMaterialList = new AuxMaterialBundleList("auxMaterials", "amat");
      myMaterialBundles = new MaterialBundleList("materials", "mat");
      myMeshList =  new MeshComponentList<FemMeshComp>(
         FemMeshComp.class, "meshes", "msh");
      myCutPlanes =  new RenderableComponentList<FemCutPlane>(
         FemCutPlane.class, "cutPlanes", "cpl");
      myFieldList =  new ComponentList<FieldComponent>(
         FieldComponent.class, "fields", "fld");
      myAttachedFrames = new RenderableComponentList<FemAttachedFrame>(
         FemAttachedFrame.class, "attachedFrames", "af");

      addFixed(myFrame);
      addFixed(myNodes);
      addFixed(myElements);
      addFixed(myShellElements);
      addFixed(myAuxiliaryMaterialList);
      addFixed(myMaterialBundles);
      addFixed(myMeshList);
      addFixed(myCutPlanes);
      addFixed(myFieldList);
      super.initializeChildComponents();
      addFixed(myAttachedFrames);
   }

   public void addAuxMaterialBundle(AuxMaterialBundle bundle) {
      if (!myAuxiliaryMaterialList.contains(bundle)) {
         for (AuxMaterialElementDesc d : bundle.getElements()) {
            bundle.checkElementDesc(this, d);
         }
         myAuxiliaryMaterialList.add(bundle);
      }
   }

   public boolean removeAuxMaterialBundle(AuxMaterialBundle bundle) {
      return myAuxiliaryMaterialList.remove(bundle);
   }

   public void clearAuxMaterialBundles() {
      myAuxiliaryMaterialList.removeAll();
   }

   public RenderableComponentList<AuxMaterialBundle> getAuxMaterialBundles() {
      return myAuxiliaryMaterialList;
   }

   public void addMaterialBundle(MaterialBundle bundle) {
      if (!myMaterialBundles.contains(bundle)) {
         myMaterialBundles.add(bundle);
      }
   }

   public boolean removeMaterialBundle(MaterialBundle bundle) {
      return myMaterialBundles.remove(bundle);
   }

   public void clearMaterialBundles() {
      myMaterialBundles.removeAll();
   }

   public RenderableComponentList<MaterialBundle> getMaterialBundles() {
      return myMaterialBundles;
   }

   /* --- Node Methods --- */

   @Override
   public PointList<FemNode3d> getNodes() {
      return myNodes;
   }

   @Override
   public FemNode3d getNode (int idx) {
      return myNodes.get(idx);
   }

   /**
    * @deprecated use {@link #getNodeByNumber} instead
    */
   public FemNode3d getByNumber(int num) {
      return myNodes.getByNumber(num);
   }

   /**
    * Locates a node within this FEM by number instead of index.
    *
    * @param num number of the node to locate
    * @return node with the specified number, or {@code null} if no such node
    * is present
    */
   public FemNode3d getNodeByNumber(int num) {
      return myNodes.getByNumber(num);
   }

   public void addNode(FemNode3d p) {
      myNodes.add(p);
   }

   public void addNodes(Collection<? extends FemNode3d> nodes) {
      myNodes.addAll(nodes);
   }

   public void addNumberedNode(FemNode3d p, int number) {
      myNodes.addNumbered(p, number);
   }

   public boolean removeNode(FemNode3d p) {

      // check if any elements dependent on this node
      List<FemElement3dBase> elems = p.getAdjacentElements();
      for (FemElement3dBase elem : elems) {
         if (myElements.contains(elem)) {
            System.err.println("Error: unable to remove node because some elements still depend on it");
            return false;
         }
      }

      // make sure no surfaces depend on it
      for (FemMeshComp fm : myMeshList) {
         if (myAutoGenerateSurface && fm.isSurfaceMesh()) {
            // ignore autogenerated surface mesh
            mySurfaceMeshValid = false;
         } else if (fm.hasNodeDependency(p)) {
            System.err.println("Error: unable to remove node because the mesh '" 
               + fm.getName() + "' still depends on it");
            return false;
         }
      }
      myInternalSurfaceMeshComp = null;


      if (myNodes.remove(p)) {
         return true;
      }
      return false;
   }

   public ArrayList<FemNodeNeighbor> getNodeNeighbors(FemNode3d node) {
      return node.getNodeNeighbors();
   }

   private LinkedList<FemNodeNeighbor> myEmptyNeighborList =
      new LinkedList<FemNodeNeighbor>();

   /**
    * Gets the indirect neighbors for a node. This is used when computing
    * soft nodal-based incompressibility. See the documentation in
    * FemNode3d.getIndirectNeighbors().
    */
   protected LinkedList<FemNodeNeighbor> getIndirectNeighbors(FemNode3d node) {
      LinkedList<FemNodeNeighbor> indirect;
      if ((indirect = node.getIndirectNeighbors()) != null) {
         return indirect;
      }
      else {
         // returning a default empty list if indirect == null
         return myEmptyNeighborList;
      }
   }

   static boolean containsNode(FemNode3d n, FemNode[] nodes) {
      for (int i = 0; i < nodes.length; i++) {
         if (nodes[i] == n) {
            return true;
         }
      }
      return false;
   }
   
   /**
    * Returns a list of all elements, volumetric and shell. This is the
    * concatination of the element lists returned by {@link #getElements()} and
    * {@link #getShellElements()}.
    *
    * @return list of all elements
    */
   public ArrayList<FemElement3dBase> getAllElements() {
      if (myAllElements == null) {
         if (myElements == null) {
            // myElements not initialized yet
            return null;
         }
         myAllElements = new ArrayList<FemElement3dBase> (
            numElements() + numShellElements());
         for (FemElement3d e : myElements) {
            myAllElements.add (e);
         }
         for (ShellElement3d e : myShellElements) {
            myAllElements.add (e);
         }
      }
      return myAllElements;
   }      

   /**
    * Returns the number of all elements, volumetric and shell. This is the
    * addition of the numbers returned by {@link #numElements()} and
    * {@link #numShellElements()}.
    *
    * @return number of all elements
    */
   public int numAllElements() {
      return getAllElements().size();
   }
   
   public double collectStrainEnergy() {
      double e = 0;
      for (FemElement3dBase elem : getElements()) {
         e += elem.getStrainEnergy();
      }
      for (FemElement3dBase elem : getShellElements()) {
         e += elem.getStrainEnergy();
      }
      return e;
   }
   
   public void setComputeStrainEnergy(boolean enable) {
      super.setComputeStrainEnergy (enable);
      if (!enable) {
         for (FemElement3dBase elem : getElements()) {
            elem.setStrainEnergy(0);
         }
         for (FemElement3dBase elem : getShellElements()) {
            elem.setStrainEnergy(0);
         }
      }
   }

   /* --- Volumetric element Methods --- */
   
   public FemElement3d getElement(int idx) {
      return myElements.get(idx);
   }

   public FemElement3d getElementByNumber(int num) {
      return myElements.getByNumber(num);
   }

   /**
    * Returns the list of volumetric elements in this model.
    *
    * @return volumetric element list
    */
   public FemElement3dList<FemElement3d> getElements() {
      return myElements;
   }
   
   public int numElements() {
      return myElements.size();
   }

   public LinkedList<FemElement3d> getElementNeighbors(FemNode3d node) {
      return node.getElementDependencies();
   }

   public FemElement3dBase getSurfaceElement (Face face) {
      return getSurfaceMeshComp().getFaceElement (face);
   }

   public void addElement(FemElement3d e) {
      myElements.add(e);
      if (myAutoGenerateSurface) {
         mySurfaceMeshValid = false;
         myInternalSurfaceMeshComp = null;
      }
   }

   public void addElements(Collection<? extends FemElement3d> elems) {
      for (FemElement3d elem : elems) {
         addElement(elem);
      }
   }

   public void addNumberedElement(FemElement3d e, int elemId) {
      myElements.addNumbered(e, elemId);
      if (myAutoGenerateSurface) {
         mySurfaceMeshValid = false;
         myInternalSurfaceMeshComp = null;
      }
   }

   public boolean removeElement(FemElement3d e) {
      boolean success = myElements.remove(e);
      if (myAutoGenerateSurface) {
         mySurfaceMeshValid = false;
         myInternalSurfaceMeshComp = null;
      }
      return success;
   }

   public void clearElements() {
      myElements.removeAll();
      for (int i = 0; i < myNodes.size(); i++) {
         myNodes.get(i).clearMass();
      }
      if (myAutoGenerateSurface) {
         mySurfaceMeshValid = false;
         myInternalSurfaceMeshComp = null;
      }
   }

   /* --- Shell element Methods --- */
   
   public int numShellElements() {
      return myShellElements.size();
   }
   
   public ShellElement3d getShellElement(int idx) {
      return myShellElements.get(idx);
   }

   public ShellElement3d getShellElementByNumber(int num) {
      return myShellElements.getByNumber(num);
   }

   /**
    * Returns the list of shell elements in this model.
    *
    * @return shell element list
    */
   public FemElement3dList<ShellElement3d> getShellElements() {
      return myShellElements;
   }

   public ShellElement3d getShellSurfaceElement (Face face) {
      return null; // finish
   }

   public void addShellElement(ShellElement3d e) {
      myShellElements.add(e);
      if (myAutoGenerateSurface) {
         mySurfaceMeshValid = false;
         myInternalSurfaceMeshComp = null;
      }
   }

   public void addShellElements(Collection<? extends ShellElement3d> elems) {
      for (ShellElement3d elem : elems) {
         addShellElement(elem);
      }
   }

   public void addNumberedShellElement(ShellElement3d e, int elemId) {
      myShellElements.addNumbered(e, elemId);
      if (myAutoGenerateSurface) {
         mySurfaceMeshValid = false;
         myInternalSurfaceMeshComp = null;
      }
   }

   public boolean removeShellElement(ShellElement3d e) {
      boolean success = myShellElements.remove(e);
      if (myAutoGenerateSurface) {
         mySurfaceMeshValid = false;
         myInternalSurfaceMeshComp = null;
      }
      return success;
   }

   public void clearShellElements() {
      myShellElements.removeAll();
      for (int i = 0; i < myNodes.size(); i++) {
         myNodes.get(i).clearMass();
      }
      if (myAutoGenerateSurface) {
         mySurfaceMeshValid = false;
         myInternalSurfaceMeshComp = null;
      }
   }

   /* --- Marker Methods --- */

   /**
    * Adds a marker to this FemModel. If the marker is not currently
    * attached to this model, then it is attached to either the nearest 
    * containing element, or the nearest element on the model's surface.
    * 
    * @param mkr
    * marker point to add to the model
    */
   public void addMarker (FemMarker mkr) {
      if (numAllElements() == 0) {
         throw new IllegalStateException (
            "Can't add marker to a FEM with no elements");
      }
      if (!mkr.getAttachment().isConnectedToFem(this)) {
         FemElement3dBase elem = findElementForMarker (
            mkr, mkr.getPosition(), /*project=*/true);
         addMarker(mkr, elem);
      }
      else {
         super.addMarker (mkr);
      }
   }
   
   private FemElement3dBase findElementForMarker (
      FemMarker mkr, Point3d pos, boolean project) {
      Point3d newLoc = new Point3d();
      FemElement3dBase elem = findNearestElement (newLoc, pos);
      if (elem != null) {
         if (project) {
            mkr.setPosition (newLoc);
         } 
         else {
            mkr.setPosition (pos);
         }
      }
      else {
         throw new InternalErrorException (
            "Unable to find nearest element to point " + pos);
      }
      return elem;
   }

   /**
    * Creates and adds a marker to this FemModel at a specified position . The
    * element to which it belongs is determined automatically. If the position
    * does not lie within the model, it is projected onto the model's surface.
    * 
    * @param pos
    * initial position for the marker
    * @return created marker
    */
   public FemMarker addMarker (Point3d pos) {
      return addMarker(pos, true);
   }

   /**
    * Creates and adds a marker to this FemModel at a specified position. The
    * element to which it belongs is determined automatically. If the position
    * does not lie within the model and {@code project == true}, it will be
    * projected onto the model's surface.
    * 
    * @param pos
    * initial position for the marker
    * @param project
    * if true and {@code pos} is outside the model, it is projected to the
    * model's surface.
    * @return created marker
    */
   public FemMarker addMarker (Point3d pos, boolean project) {
      if (numAllElements() == 0) {
         throw new IllegalStateException (
            "Can't add marker to a FEM with no elements");
      }
      FemMarker mkr = new FemMarker();
      FemElement3dBase elem = findElementForMarker (mkr, pos, project);
      addMarker(mkr, elem);
      return mkr;
   }
   
   public FemMarker addNumberedMarker(Point3d pos, int markerId) {
      return addNumberedMarker(pos, true, markerId);
   }

   public FemMarker addNumberedMarker (
      Point3d pos, boolean project, int markerId) {
      if (numAllElements() == 0) {
         throw new IllegalStateException (
            "Can't add marker to a FEM with no elements");
      }
      FemMarker mkr = new FemMarker();
      FemElement3dBase elem = findElementForMarker (mkr, pos, project);
      addMarker(mkr, elem, markerId);
      return mkr;
   }

   /* --- Nearest Node and Element Query Methods --- */
   
   @Override
   protected void updateBVHierarchies() {
      if (myAABBTree == null) {
         myAABBTree = new AABBTree();
         // BVH should contain all elements, plus isolated nodes
         int niso = 0;
         for (FemNode3d n : myNodes) {
            if (n.getAdjacentElements().size() == 0) {
               niso++;
            }
         }
         ArrayList<FemElement3dBase> elist = getAllElements();
         Boundable[] elements = new Boundable[elist.size() + niso];
         int k = 0;
         for (int i=0; i<elist.size(); i++) {
            elements[k++] = elist.get(i);
         }
         if (niso > 0) {
            for (FemNode3d n : myNodes) {
               if (n.getAdjacentElements().size() == 0) {
                  elements[k++] = n;
               }
            }
         }
         myAABBTree.build(elements, elements.length);
      }
      else {
         myAABBTree.update();
      }
      myBVTreeValid = true;
   }   

   /**
    * Returns the element within an FEM that contains a specified
    * point, or <code>null</code> if there is no such element.
    * 
    * @param pnt Point for which containing element is desired.
    * @return containing element, or null.
    */
   public FemElement3d findContainingElement(Point3d pnt) {
      BVTree bvtree = getBVTree();
      ArrayList<BVNode> nodes = new ArrayList<BVNode>(16);
      bvtree.intersectPoint(nodes, pnt);
      if (nodes.size() == 0) {
         return null;
      }
      for (BVNode n : nodes) {
         Boundable[] elements = n.getElements();
         for (int i = 0; i < elements.length; i++) {
            if (elements[i] instanceof FemElement3d) {
               boolean inside = ((FemElement3d)elements[i]).isInside(pnt);
               if (inside) {
                  return (FemElement3d)elements[i];
               }
            }
         }
      }
      return null;
   }

   /**
    * Returns the nearest surface element to a specified point,
    * which is found by projecting the point onto the FEM surface.
    * The location of the projection is returned in <code>loc</code>.
    * 
    * @param loc Projected location of the point onto the surface.
    * @param pnt Point for which nearest surface element is desired.
    * @return Nearest surface element.
    */
   public FemElement3dBase findNearestSurfaceElement(Point3d loc, Point3d pnt) {
      Vector2d coords = new Vector2d();
      PolygonalMesh surf = getSurfaceMesh();
      if (surf == null || surf.numFaces() == 0) {
         surf = getInternalSurfaceMesh();
      }
      if (surf != null) {
         Face face = BVFeatureQuery.getNearestFaceToPoint (
            loc, coords, surf, pnt);
         FemElement3dBase elem = getSurfaceElement(face);
         if (elem == null) {
            throw new InternalErrorException (
               "surface element not found for face");
         }
         return elem;
      }
      else {
         return null;
      }
   }

   /**
    * Returns the nearest element to {@code pnt} that satisfies {@code filter},
    * or {@code null} if no such element exists. The nearest point on the element
    * to {@code pnt} is returned in {@code loc}. If {@code pnt} is contained
    * within an element, that element is returned and {@code loc} is set to
    * {@code pnt}.
    *
    * @param loc returns the nearest point on the element to {@code pnt}
    * @param pnt point to query
    * @param filter filter to restrict which elements are considered
    * @return nearest element satisfying {@code filter}, or {@code null}
    */
   public FemElement3dBase findNearestElement (
      Point3d loc, Point3d pnt, ElementFilter filter) {
      FemElement3dBase e = null;
      if (numElements() > 0) {
         e = findContainingElement (pnt);
      }
      if (e == null) {
         BVFeatureQuery query = new BVFeatureQuery();
         PointElem3dDistanceCalculator calc =
            new PointElem3dDistanceCalculator (filter);
         calc.setPoint (pnt);
         e = (FemElement3dBase)query.nearestObjectToPoint (
            loc, getBVTree(), calc);
      }
      else if (loc != null) {
         loc.set(pnt);
      }
      return e;
   }      

   /**
    * Returns the element within an FEM that contains a specified point, or if
    * there is no such element, finds the nearest element.
    * 
    * @param loc (optional) If non-null, returns the location of the
    * point, within the FEM or projected onto the nearest element.
    * @param pnt Point for which the nearest element is desired.
    * @return Nearest element.
    */
   public FemElement3dBase findNearestElement (Point3d loc, Point3d pnt) {
      return findNearestElement (loc, pnt, null);
   }
   
   /**
    * Returns the volumetric element within an FEM that contains a specified
    * point, or if there is no such element, finds the nearest element.
    * 
    * @param loc (optional) If non-null, returns the location of the point,
    * within the FEM or projected onto the nearest element.
    * @param pnt Point for which the nearest element is desired.
    * @return Nearest element.
    */
   public FemElement3d findNearestVolumetricElement (Point3d loc, Point3d pnt) {
      return (FemElement3d)findNearestElement (
         loc, pnt, e -> e instanceof FemElement3d);
   }
   
   /**
    * Returns the shell element within an FEM that is nearest to a
    * specified point.
    * 
    * @param loc (optional) If non-null, returns the location of the
    * point projected onto the nearest element.
    * @param pnt Point for which the nearest element is desired.
    * @return Nearest element.
    */
   public ShellElement3d findNearestShellElement (Point3d loc, Point3d pnt) {
      return (ShellElement3d)findNearestElement (
         loc, pnt, e -> e instanceof ShellElement3d);
   }
   
   /**
    * Finds the nearest node to a specified point that is within
    * a specified maximum distance. If no node is within the
    * specified maximum distance, <code>null</code> is returned.
    * 
    * @param pnt Point for which the nearest node should be located
    * @param maxDist Maximum distance that the node must be from the
    * point. If <code>maxDist</code> &lt; 0, then <code>null</code>
    * will be returned.
    * @return Nearest point within the prescribed distance, or <code>null</code>
    * if there is no such point
    */
   public FemNode3d findNearestNode (Point3d pnt, double maxDist) {
      if (maxDist < 0) {
         return null;
      }
      BVTree bvtree = getBVTree();
      ArrayList<BVNode> bvnodes = new ArrayList<BVNode>();
      bvtree.intersectSphere(bvnodes, pnt, maxDist);
      FemNode3d nearest = null;
      double dist = 1 + 2 * maxDist;
      for (BVNode n : bvnodes) {
         Boundable[] elements = n.getElements();
         for (int i = 0; i < elements.length; i++) {
            if (elements[i] instanceof FemElement3dBase) {
               FemElement3dBase e = (FemElement3dBase)elements[i];
               for (int k = 0; k < e.numNodes(); k++) {
                  double d = e.myNodes[k].getPosition().distance(pnt);
                  if (d < dist && d <= maxDist) {
                     dist = d;
                     nearest = e.myNodes[k];
                  }
               }
            }
            else if (elements[i] instanceof FemNode3d) {
               FemNode3d node = (FemNode3d)elements[i];
               double d = node.getPosition().distance(pnt);
               if (d < dist && d <= maxDist) {
                  dist = d;
                  nearest = node;
               }
            }
         }
      }
      return nearest;
   }

   private static class NodePointDistance implements Comparator<FemNode3d> {

      Point3d myPoint;

      NodePointDistance (Point3d pnt) {
         myPoint = pnt;
      }

      public int compare (FemNode3d n0, FemNode3d n1) {
         double d0 = n0.distance (myPoint);
         double d1 = n1.distance (myPoint);
         if (d0 < d1) {
            return -1;
         }
         else if (d0 == d1) {
            return 0;
         }
         else {
            return 1;
         }
      }
   }

   /**
    * Finds and returns a list of all the nodes of an FEM that are within a
    * specified maximum distance of a specified point. The nodes are sorted
    * from nearest to farthest. If no node is within the maximum distance, the
    * returned list is empty.
    * 
    * @param pnt Point for which the nearest nodes should be located
    * @param maxDist Maximum distance that the nodes must be from the
    * point
    * @return List of the nearest points
    */
   public ArrayList<FemNode3d> findNearestNodes (Point3d pnt, double maxDist) {
      ArrayList<FemNode3d> nodes = new ArrayList<>();

      BVTree bvtree = getBVTree();
      ArrayList<BVNode> bvnodes = new ArrayList<BVNode>();
      bvtree.intersectSphere(bvnodes, pnt, maxDist);
      HashSet<FemNode3d> checked = new HashSet<>();
      for (BVNode n : bvnodes) {
         Boundable[] elements = n.getElements();
         for (int i = 0; i < elements.length; i++) {
            if (elements[i] instanceof FemElement3dBase) {
               FemElement3dBase e = (FemElement3dBase)elements[i];
               for (int k = 0; k < e.numNodes(); k++) {
                  FemNode3d node = e.myNodes[k];
                  if (!checked.contains(node)) {
                     if (node.distance (pnt) <= maxDist) {
                        nodes.add (node);
                     }
                     checked.add (node);
                  }
               }
            }
            else if (elements[i] instanceof FemNode3d) {
               FemNode3d node = (FemNode3d)elements[i];
               if (!checked.contains(node)) {
                  if (node.distance (pnt) <= maxDist) {
                     nodes.add (node);
                  }
                  checked.add (node);
               }
            }
         }
      }
      Collections.sort (nodes, new NodePointDistance (pnt));
      return nodes;
   }

   /* --- Mesh Component Methods --- */

   public FemMeshComp addMesh(MeshBase mesh) {
      String meshName =
         ModelComponentBase.makeValidName(mesh.getName(), null, myMeshList);
      return addMesh(meshName, mesh);
   }

   public FemMeshComp addMesh(String name, MeshBase mesh) {
      mesh.setFixed(false);
      mesh.setColorsFixed(false);
      FemMeshComp surf = FemMeshComp.createEmbedded(this, mesh);
      surf.setName(name);
      doAddMeshComp(surf);
      return surf;
   }

   private void doAddMeshComp(FemMeshComp mesh) {
      mesh.setCollidable (Collidability.INTERNAL);
      myMeshList.add(mesh);
   }

   public FemMeshComp getMeshComp(String name) {
      return myMeshList.get(name);
   }

   public FemMeshComp getMeshComp(int idx) {
      return myMeshList.get(idx);
   }

   public MeshComponentList<FemMeshComp> getMeshComps() {
      return myMeshList;
   }

   public int numMeshComps() {
      return myMeshList.size();
   }

   public void addMeshComp (FemMeshComp surf) {
      if (surf.getParent() == myMeshList) {
         throw new IllegalArgumentException (
            "FemModel3d already contains specified mesh component");
      }
      if (surf.myFem == this) {
         surf.setCollidable (Collidability.INTERNAL);
         myMeshList.add (surf);
      }
      else {
         throw new IllegalArgumentException (
            "FemMeshComp does not reference the FEM to which is is being added");
      }
   }

   public boolean removeMeshComp (FemMeshComp surf) {
      if (surf == myMeshList.get(0)) {
         throw new IllegalArgumentException (
            "First mesh reserved for default surface and cannot be removed");
      }
      else {
         return myMeshList.remove(surf);
      }
   }

   public void clearMeshComps() {
      for (int i=myMeshList.size()-1; i>0; i--) {
         myMeshList.remove (i);
      }
      mySurfaceMeshValid = false;
      myInternalSurfaceMeshComp = null;
   }

   /* --- Cut Plane Methods --- */

   public FemCutPlane getCutPlane(int idx) {
      return myCutPlanes.get(idx);
   }

   public RenderableComponentList<FemCutPlane> getCutPlanes() {
      return myCutPlanes;
   }

   /**
    * Returns the number of cut planes in this model.
    *
    * @return number of cut planes
    */
   public int numCutPlanes() {
      return myCutPlanes.size();
   }

   /**
    * Adds a cut plane to this model.
    *
    * @param cutPlane cut plane to add
    */
   public void addCutPlane (FemCutPlane cutPlane) {
      if (cutPlane.getParent() == myCutPlanes) {
         throw new IllegalArgumentException (
            "FemModel3d already contains specified cut plane component");
      }
      myCutPlanes.add (cutPlane);
   }

   /**
    * Removes a cut plane from this model.
    *
    * @param cutPlane cut plane to remove
    * @return {@code true} if the cut plane was present and was removed
    */
   public boolean removeCutPlane (FemCutPlane cutPlane) {
      return myCutPlanes.remove(cutPlane);
   }

   /**
    * Removes all cut planes from this model.
    */
   public void clearCutPlanes() {
      for (int i=myCutPlanes.size()-1; i>0; i--) {
         myCutPlanes.remove (i);
      }
   }

   /* --- Field Component Methods --- */

   public FieldComponent getField (String name) {
      return myFieldList.get(name);
   }

   public ComponentList<FieldComponent> getFields() {
      return myFieldList;
   }

   public int numFields() {
      return myFieldList.size();
   }

   public void addField (FieldComponent field) {
      if (field.getParent() == myFieldList) {
         throw new IllegalArgumentException (
            "FemModel3d already contains specified field component");
      }
      myFieldList.add (field);
   }

   public boolean removeField (FieldComponent field) {
      return myFieldList.remove(field);
   }

   public void clearFields() {
      for (int i=myFieldList.size()-1; i>0; i--) {
         myFieldList.remove (i);
      }
   }

   /* --- AttachedFrame Methods --- */

   /**
    * Adds an {@link FemAttachedFrame} to this FemModel. If the frame is not 
    * currently attached to this model, then it is attached to either the 
    * nearest containing element, or the nearest element on the model's surface.
    * 
    * @param frm
    * attached frame to add to the model
    */
   public void addAttachedFrame (FemAttachedFrame frm) {
      if (numAllElements() == 0) {
         throw new IllegalStateException (
            "Can't add frame to a FEM with no elements");
      }
      if (!frm.getAttachment().isConnectedToFem(this)) {
         FemElement3dBase elem = findElementForAttachedFrame (
            frm, frm.getPose(), /*project=*/true);
         addAttachedFrame (frm, elem);
      }
      else {
         myAttachedFrames.add (frm);
      }
   }
   
   private FemElement3dBase findElementForAttachedFrame (
      FemAttachedFrame frm, RigidTransform3d TFW, boolean project) {
      Point3d newLoc = new Point3d();
      FemElement3dBase elem = findNearestElement (newLoc, new Point3d(TFW.p));
      if (elem != null) {
         if (project) {
            frm.setPose (TFW);
         } 
         else {
            frm.setPose (TFW);
         }
      }
      else {
         throw new InternalErrorException (
            "Unable to find nearest element to point " + TFW.p);
      }
      return elem;
   }

   /**
    * Creates and adds a FemAttachedFrame to this FemModel at a specified
    * pose {@code TFW}. The element to which it belongs is determined
    * automatically. If the position of {@code TFW} does not lie within the
    * model, it is projected onto the model's surface.
    * 
    * @param TFW
    * initial pose (position and orientation) for the attached frame
    * @return created attached frame
    */
   public FemAttachedFrame addAttachedFrame (RigidTransform3d TFW) {
      return addAttachedFrame (TFW, true);
   }

   /**
    * Creates and adds a FemAttachedFrame to this FemModel at a specified pose
    * {@code TFW}. The element to which it belongs is determined
    * automatically. If the position of {@code TFW} does not lie within the
    * model and {@code project == true}, it will be projected onto the model's
    * surface.
    * 
    * @param TFW
    * initial pose (position and orientation) for the attached frame
    * @param project
    * if true and the position of {@code TFW} is outside the model, it is
    * projected to the model's surface.
    * @return created attached frame
    */
   public FemAttachedFrame addAttachedFrame (
      RigidTransform3d TFW, boolean project) {
      if (numAllElements() == 0) {
         throw new IllegalStateException (
            "Can't add attached frame to a FEM with no elements");
      }
      FemAttachedFrame frm = new FemAttachedFrame(TFW);
      FemElement3dBase elem = findElementForAttachedFrame (frm, TFW, project);
      addAttachedFrame (frm, elem);
      return frm;
   }
   
   /**
    * Adds an attached frame to this FemModel3d and attaches it to the
    * specified element. The element must belong to this model.
    *
    * @param frm attached frame to add
    * @param elem element to attach the frame to
    * @throws IllegalArgumentException if {@code elem} is not contained
    * within this model
    */
   public void addAttachedFrame (FemAttachedFrame frm, FemElement3dBase elem) {
      if (!ModelComponentBase.recursivelyContains (this, elem)) {
         throw new IllegalArgumentException (
            "element not contained within model");
      }
      frm.setFromElement (elem);
      myAttachedFrames.add (frm);
   }

   /**
    * Adds an attached frame to this FemModel3d and attaches it to a weighted
    * combination of the specified nodes.
    *
    * @param frm attached frame to add
    * @param nodes nodes to attach the frame to
    * @param weights weights for each node
    */
   public void addAttachedFrame (
      FemAttachedFrame frm,
      Collection<? extends FemNode3d> nodes, VectorNd weights) {
      frm.setFromNodes (new ArrayList<>(nodes), weights);
      myAttachedFrames.add (frm);
   }

   /**
    * Adds an attached frame to this FemModel3d and attaches it to a weighted
    * combination of the specified nodes.
    *
    * @param frm attached frame to add
    * @param nodes nodes to attach the frame to
    * @param weights weights for each node
    */
   public void addAttachedFrame (
      FemAttachedFrame frm, FemNode3d[] nodes, double[] weights) {
      frm.setFromNodes (nodes, weights);
      myAttachedFrames.add (frm);
   }

   /**
    * Adds an attached frame to this FemModel3d and attaches it to the
    * specified nodes using inverse-distance weighting based on the frame's
    * current pose.
    *
    * @param frm attached frame to add
    * @param nodes nodes to attach the frame to
    * @return {@code false} if the weighting computation did not fully converge
    */
   public boolean addAttachedFrame (
      FemAttachedFrame frm, Collection<? extends FemNode3d> nodes) {
      boolean status = frm.setFromNodes (new ArrayList<>(nodes));
      myAttachedFrames.add (frm);
      return status;
   }

   /**
    * Adds an attached frame to this FemModel3d and attaches it to the
    * specified nodes using inverse-distance weighting based on the frame's
    * current pose.
    *
    * @param frm attached frame to add
    * @param nodes nodes to attach the frame to
    * @return {@code false} if the weighting computation did not fully converge
    */
   public boolean addAttachedFrame (FemAttachedFrame frm, FemNode3d[] nodes) {
      boolean status = frm.setFromNodes (nodes);
      myAttachedFrames.add (frm);
      return status;
   }

   /**
    * Removes an attached frame from this FemModel3d.
    *
    * @param frm attached frame to remove
    * @return {@code true} if the frame was found and removed
    */
   public boolean removeAttachedFrame (FemAttachedFrame frm) {
      return myAttachedFrames.remove (frm);
   }

   /**
    * Returns the list of attached frames in this FemModel3d.
    *
    * @return list of attached frames
    */
   public RenderableComponentList<FemAttachedFrame> getAttachedFrames() {
      return myAttachedFrames;
   }

   /**
    * Removes all attached frames from this FemModel3d.
    */
   public void clearAttachedFrames() {
      myAttachedFrames.clear();
   }

   /* --- Surface Methods --- */
   
   /**
    * Returns the surface mesh vertex (if any) associated with a specified
    * node. The mesh checked is the one returned by {@link #getSurfaceMesh}.
    * 
    * @param node node to check
    * @return surface vertex associated with <code>node</code>, or
    * <code>null</code> if no such vertex exists
    */
   public Vertex3d getSurfaceVertex (FemNode3d node) {
      FemMeshComp femMesh = getSurfaceMeshComp();
      if (femMesh != null) {
         return femMesh.getVertexForNode (node);
      }
      else {
         return null;
      }
   }

   /**
    * Returns the FEM node (if any) associated with a specified
    * surface mesh vertex. The mesh checked is the one returned by 
    * {@link #getSurfaceMesh}.
    * 
    * @param vtx vertex to check
    * @return FEM node associated with <code>vtx</code>, or
    * <code>null</code> if no such node exists
    */
   public FemNode3d getSurfaceNode (Vertex3d vtx) {
      FemMeshComp femMesh = getSurfaceMeshComp();
      if (femMesh != null) {
         return femMesh.getNodeForVertex (vtx);
      }
      else {
         return null;
      }
   }

   /**
    * Returns true if a specified node lies on the surface mesh returned by 
    * {@link #getSurfaceMesh}.
    * 
    * @param node node to check
    * @return <code>true</code> if <code>node</code> lies on the surface mesh
    */
   public boolean isSurfaceNode (FemNode3d node) {
      return getSurfaceVertex (node) != null;
   }

   /**
    * Returns true if a specified node pair lies along an edge of the surface
    * mesh returned by {@link #getSurfaceMesh}.
    * 
    * @param node0 first node to check
    * @param node1 secnd node to check
    * @return <code>true</code> if both nodes form an edge on the surface mesh
    */
   public boolean isSurfaceEdge (FemNode3d node0, FemNode3d node1) {
      FemMeshComp femMesh = getSurfaceMeshComp();
      if (femMesh != null) {
         return femMesh.isSurfaceEdge (node0, node1);
      }
      else {
         return false;
      }
   }

   /**
    * Recreates the surface mesh based on all elements
    */
   protected void createDefaultSurfaceMesh (FemMeshComp meshc) {
      // by default, build fine surface mesh if quadratic elements present
      if (numQuadraticElements() > 0) {
         meshc.createFineSurface (3, e -> true);
      }
      else {
         meshc.createSurface (e -> true);
      }
   }

   public FemMeshComp createSurfaceMesh (ElementFilter efilter) {
      FemMeshComp femMesh = doGetSurfaceMeshComp();
      femMesh.createSurface (efilter);
      // mySurfaceMesh = (PolygonalMesh)femMesh.getMesh();
      mySurfaceMeshValid = true;
      myInternalSurfaceMeshComp = null;
      // disable auto regeneration since mesh was manually created
      myAutoGenerateSurface = false;   
      return femMesh;
   }

   // Returns the FemMeshComp component for the surface mesh. If appropriate, the
   // surface is generated on demand
   public FemMeshComp getSurfaceMeshComp() {

      if (myMeshList.size() < 1) {
         throw new IllegalArgumentException (
            "Default surface mesh component has been removed");
      }

      // if auto, take first.  If not, take first one marked as a surface mesh;
      if (!mySurfaceMeshValid) {
         if (myAutoGenerateSurface) {
            FemMeshComp meshc = doGetSurfaceMeshComp();
            createDefaultSurfaceMesh (meshc);
            mySurfaceMeshValid = true;
            myInternalSurfaceMeshComp = null;
            MeshBase mesh = meshc.getMesh(); // grab newly created mesh
            // paranoid: call in case mesh is rendered directly before
            // prerender()
            PolygonalMesh smesh = (PolygonalMesh)mesh;
            smesh.saveRenderInfo(myRenderProps);
            return meshc;
         }
         else {
            return null;
         }         
      }
      else {
         return myMeshList.get(0);
      }
   }      

   public PolygonalMesh getSurfaceMesh() {
      FemMeshComp sfm = getSurfaceMeshComp();
      if (sfm != null) {
         return (PolygonalMesh)sfm.getMesh();
      }
      else {
         return null;
      }
   }

   private PolygonalMesh getInternalSurfaceMesh() {
      if (myInternalSurfaceMeshComp == null) {
         myInternalSurfaceMeshComp = new FemMeshComp(this);
         myInternalSurfaceMeshComp.markSurfaceMesh (true);
         createDefaultSurfaceMesh (myInternalSurfaceMeshComp);
      }
      return (PolygonalMesh)myInternalSurfaceMeshComp.getMesh();
   }

   private void testSimpleSurfaceMesh() {
      FemMeshComp sfm = getSurfaceMeshComp();
      if (sfm != null) {
         for (Vertex3d vtx : sfm.getMesh().getVertices()) {
            FemNode3d node = getSurfaceNode (vtx);
            if (node == null) {
               throw new TestException (
                  "no node found for vertex "+vtx.getIndex());
            }
            Vertex3d chk = getSurfaceVertex (node);
            if (chk != vtx) {
               throw new TestException (
                  "no vertex found for node "+node.getNumber());
            }
         }
         System.out.println ("SURFACE OK");
      }
   }

   @Override
   public int numSurfaceMeshes() {
      return MeshComponent.numSurfaceMeshes (myMeshList);
   }

   @Override
   public PolygonalMesh[] getSurfaceMeshes() {
      return MeshComponent.getSurfaceMeshes (myMeshList);
   }

   private FemMeshComp doGetSurfaceMeshComp() {
      if (myMeshList.size()==0 || !myMeshList.get(0).isSurfaceMesh()) {
         throw new InternalErrorException (
            "surface mesh component missing from mesh list");
      }
      return myMeshList.get(0);
   }

   public void setAutoGenerateSurface(boolean val) {
      if (val != myAutoGenerateSurface) {
         myAutoGenerateSurface = val;
      }
   }

   public boolean isAutoGeneratingSurface() {
      return myAutoGenerateSurface;
   }

   public boolean isSurfaceMeshValid() {
      return mySurfaceMeshValid;
   }

   public FemMeshComp setSurfaceMesh(PolygonalMesh mesh) {
      // Create embedded mesh
      FemMeshComp surfMesh = doGetSurfaceMeshComp();
      FemMeshComp.createEmbedded(surfMesh, mesh);
      myAutoGenerateSurface = false;
      mySurfaceMeshValid = true;
      myInternalSurfaceMeshComp = null;
      return surfMesh;
   }
   
   public void setSurfaceMeshComp(FemMeshComp mesh) {
      myAutoGenerateSurface = false;
      mySurfaceMeshValid = true;
      myInternalSurfaceMeshComp = null;
      FemMeshComp oldSurface = doGetSurfaceMeshComp();
      if (mesh.getModel() != this) {
         throw new InternalErrorException("Mesh does not belong to model");
      }
      myMeshList.set(0, mesh);
   }

   public void invalidateSurfaceMesh() {
      mySurfaceMeshValid = false;
      myInternalSurfaceMeshComp = null;
   }

   /* --- Collidable Methods --- */

   @Override
   public void getCollidables(List<Collidable> list, int level) {
      list.add(this);
      // traverse forward for additional collidables (e.g. FemMeshComp)
      recursivelyGetLocalComponents (this, list, Collidable.class);
   }

   @Override
   public Collidable getCollidableAncestor() {
      return null;
   }

   @Override
   public boolean isCompound() {
      return true;
   }

   @Override
   public boolean isDeformable () {
      return true;
   }

   /* --- Transform Methods --- */
   
   public void transformGeometry(AffineTransform3dBase X) {
      TransformGeometryContext.transform (this, X, 0);
   }

   public void transformGeometry (
      GeometryTransformer gtr, TransformGeometryContext context, int flags) {

      // note that these bounds, if present, are explicitly set by the user, 
      // so it is appropriate to transform rather then recompute them
      if (myMinBound != null) {
         gtr.transformPnt (myMinBound);
      }
      if (myMaxBound != null) {
         gtr.transformPnt (myMaxBound);
      }
      myBVTreeValid = false;
   }

   public void addTransformableDependencies (
      TransformGeometryContext context, int flags) {
      for (FemNode3d n : myNodes) {
         context.add (n);
         n.addTransformableDependencies (context, flags);
      }
      context.addAll (myNodes);
      context.addAll (myMarkers);
      context.addAll (myAttachedFrames);
      context.addAll (myMeshList);
      context.addAll (myCutPlanes);
      context.addAll (myAuxiliaryMaterialList);
      context.addAll (myMaterialBundles);
   }

   @Override
   public void scaleDistance(double s) {
      super.scaleDistance(s);
      myAuxiliaryMaterialList.scaleDistance(s);
      myMaterialBundles.scaleDistance(s);
      myVolume *= (s * s * s);
      updateSlavePos();
   }

   @Override
   public void scaleMass(double s) {
      super.scaleMass(s);
      myAuxiliaryMaterialList.scaleMass(s);
      myMaterialBundles.scaleMass(s);
   }

   /* --- Connectable Body Methods --- */

   public void addConnector (BodyConnector c) {
      if (myConnectors == null) {
         myConnectors = new ArrayList<BodyConnector>();
      }
      myConnectors.add (c);
   }

   public void removeConnector (BodyConnector c) {
      if (myConnectors == null || !myConnectors.remove (c)) {
         throw new InternalErrorException ("connector not found");
      }
      if (myConnectors.size() == 0) {
         myConnectors = null;
      }
   }

   public boolean containsConnector (BodyConnector c) {
      return (myConnectors != null && myConnectors.contains(c)); 
   }

   public List<BodyConnector> getConnectors() {
      return myConnectors;
   }
   
   public void transformPose (RigidTransform3d T) {
      if (isFrameRelative()) {
         RigidTransform3d TFW = new RigidTransform3d();
         TFW.mul (T, myFrame.getPose());
         myFrame.setPose (TFW);        
      }
      else {
         Point3d pos = new Point3d();
         for (FemNode n : myNodes) {
            n.getPosition (pos);
            pos.transform (T);
            n.setPosition (pos);
         }
      }
      updatePosState();
   }

   @Override
   public boolean isFreeBody() {
      // XXX TODO need to finish
      return true;
   }
   
   @Override
   public boolean isGrounded() {
      return myGroundedP;
   }
   
   public void setGrounded (boolean grounded) {
      myGroundedP = grounded;
   }

   /* --- Structure Change Methods --- */

   protected void doclear() {
      super.doclear();
      myElements.clear();
      myShellElements.clear();
      myNodes.clear();
      myAuxiliaryMaterialList.removeAll();
      myMaterialBundles.removeAll();
      clearMeshComps();
   }

   protected void clearCachedData(ComponentChangeEvent e) {
      super.clearCachedData(e);
      if (e instanceof StructureChangeEvent) {
         StructureChangeEvent sce = (StructureChangeEvent)e;
         if (sce.getComponent() == myElements ||
             sce.getComponent() == myShellElements) {
            // need to completely rebuild the tree since the elements
            // may have changed
            myAABBTree = null;
            myBVTreeValid = false;
         }
      }
      mySolveMatrix = null;
      mySoftIncompMethodValidP = false;
      myHardIncompMethodValidP = false;
      myHardIncompConfigValidP = false;
      myAllElements = null;
      myElementColoring = null;
      myNumTetElements = -1; // invalidates all element counts
   }

   @Override
   protected void clearCachedMaterialData() {
      super.clearCachedMaterialData();
      myParallelCheckValid = false;
      myParallelFields = null;
   }

   // Called when the geometry (but not the topology) of one or
   // more underlying components changes. There is no need to
   // invalidate element-wise rest data, since that
   // should have already been done when the nodes themselves
   // were transformed.
   private void handleGeometryChange() {

      myBVTreeValid = false;
      invalidateStressAndStiffness();
      invalidateNodalRestVolumes();
      myRestVolumeValid = false;
      updateSlavePos();
   }

   public void handleComponentChanged (ComponentChangeEvent e) {

      super.handleComponentChanged (e);
      if (e.getCode() == ComponentChangeEvent.Code.STRUCTURE_CHANGED) {
         if (e.getComponent() == myElements ||
             e.getComponent() == myShellElements ||
             e.getComponent() == myNodes) {
            // XXX this invalidates the surface mesh even during scanning
            // which we don't really want. Specifically, the postscan
            // for nodes and elements issue a change event from 
            // myComonents.scanEnd(). 
            if (myAutoGenerateSurface) {
               invalidateSurfaceMesh();               
            }
            for (FieldComponent field : myFieldList) {
               field.clearCacheIfNecessary();
            }
            if (e.getComponent() == myElements) {
               // state changes because this may change the incompressibility 
               // constraint
               e.setStateChanged (true);
            }
         }
         else if (e.getComponent() == myMeshList) {
            // adding a mesh may change if stress/strain values have
            // to be computed at nodes
            if (!isScanning()) {
               if (updateStressStrainRenderFlags() != 0) {
                  updateStressAndStiffness();
               }
            }
         }
      }
      else if (e.getCode() == ComponentChangeEvent.Code.GEOMETRY_CHANGED) { 
         handleGeometryChange();
      }
   }

   @Override
   protected void notifyStructureChanged(Object comp) {
      clearCachedData(null);
      super.notifyStructureChanged(comp);
   }

   // update, if necessary, nodal rest volumes
   protected void invalidateNodalRestVolumes() {
      myNodalRestVolumesValidP = false;
   }

   @Override
   public void invalidateRestData() {
      super.invalidateRestData();
      invalidateNodalRestVolumes();
   }

   public void resetRestPosition() {
      for (FemNode3d n : myNodes) {
         n.resetRestPosition();
      }
      invalidateRestData();
      notifyParentOfChange(new ComponentChangeEvent(Code.STRUCTURE_CHANGED));
   }

   /* --- HasSlaveObjects Methods --- */
   
   public void updateSlavePos() {
      super.updateSlavePos();
      myMeshList.updateSlavePos();
      if (myFrameConstraint != null && !myFrameRelativeP) {
         myFrameConstraint.updateFramePose(/*frameRelative=*/false);
      }
   }

   public void invalidateElementRotationData() {
      for (FemElement3d elem : myElements) {
         elem.invalidateRotationData();
      }
      for (ShellElement3d elem : myShellElements) {
         elem.invalidateRotationData();
      }
   }      

   /* --- Volume and Inversion Methods --- */

   public boolean isAbortOnInvertedElements() {
      return myAbortOnInvertedElems;
   }

   public void setAbortOnInvertedElements(boolean set) {
      myAbortOnInvertedElems = set;
   }

   public void setWarnOnInvertedElements(boolean set) {
      myWarnOnInvertedElems = set;
   }

   public boolean isWarnOnInvertedElements() {
      return myWarnOnInvertedElems;
   }

   /**
    * Mark as inverted any element whose rest Jacobians are inverted.
    * This is intended as a debugging tool that can be called by the
    * application to check for inverted rest elements.
    */
   boolean done = false;

   public int markInvertedRestElements() {
      int cnt = 0;
      for (FemElement3dBase e : getAllElements()) {
         IntegrationData3d[] idata = e.getIntegrationData();
         boolean inverted = false;
         for (int i = 0; i < idata.length; i++) {
            if (idata[i].myDetJ0 <= 0) {
               inverted = true;
            }
         }
         if (inverted) {
            e.setInverted(true);
            if (!done) {
               System.out.println("elem=" + e.getNumber());
               done = true;
            }

            cnt++;
         }
      }
      return cnt;
   }

   /**
    * Checks for inverted elements. The number of inverted elements is stored in
    * myNumInverted. The minimum determinant, and the associated element, is
    * stored in myMinDetJ and myMinDetJElement.
    */
   protected void updateVolumeAndCheckForInversion() {
      // special implementation of updateVolume that checks for inverted
      // Jacobians
      double volume = 0;
      clearElementConditionInfo();
      boolean amatsInvertible = areInvertible (getAugmentingMaterials());
      double[] detJs = computeElementVolumes (/*returnDetJs=*/true);
      int nvolElems = myElements.size();
      ArrayList<FemElement3dBase> allElems = getAllElements();
      for (int k=0; k<allElems.size(); k++) {
         FemElement3dBase e = allElems.get(k);
         FemMaterial mat = getElementMaterial(e);
         // volumetric elements come first in allElems, and their volumes
         // have already been computed
         double detJ = (k < nvolElems ? detJs[k] : e.computeVolumes());
         e.setInverted(false);
         boolean invertible = (e.materialsAreInvertible() && amatsInvertible);
         if (!mat.isLinear() && !invertible) {
            checkElementCondition (e, detJ, myCheckForInvertedElems);
         }
         volume += e.getVolume();
      }
      myVolume = volume;
      myVolumeValid = true;
   }

   public boolean isVolumeValid() {
      return myVolumeValid;
   }
   
   /* --- Advance and Initialize --- */
   
   public void recursivelyFinalizeAdvance(
      StepAdjustment stepAdjust, double t0, double t1, int flags, int level) {

      // we can update volumes and check for inversion in about 1/20 the time
      // it takes to update forces, so we do that instead:
      updateVolumeAndCheckForInversion();
      if (stepAdjust != null && myMinDetJ <= detJStepReductionLimit) {
         stepAdjust.recommendAdjustment(
            0.5, "detJ "+myMinDetJ+" below limit of "+detJStepReductionLimit +
            ", element " + myMinDetJElement.getNumber());
      }
      // update forces if any of the meshes use stress/strain plotting.  This
      // will happen anyway if updateForcesAtStepEnd is true.
      boolean updateForces = getUpdateForcesAtStepEnd();
      if (!updateForces) {
         for (FemMeshComp mc : myMeshList) {
            if (mc.getSurfaceRendering().usesStressOrStrain()) {
               updateForces = true;
               break;
            }
         }
      }
      // invalidate display meshes for any cut planes
      for (FemCutPlane cutplane : myCutPlanes) {
         if (cutplane.getSurfaceRendering().usesStressOrStrain()) {
            updateForces = true;
         }
         cutplane.invalidateMesh();
      }
      if (updateForces) {
         applyForces (t1);
      }
   }
   
   public void recursivelyInitialize(double t, int level) {
      if (t == 0) {
         setNodalIncompBlocksAllocated (
            getSoftIncompMethod()==IncompMethod.NODAL);

         for (FemElement3d e : myElements) {
            e.invalidateRestData();
            e.setInverted(false);
            for (int k = 0; k < e.numPressureVals(); k++) {
               e.myLagrangePressures[k] = 0;
            }
         }
         for (ShellElement3d e : myShellElements) {
            e.invalidateRestData();
            e.setInverted(false);
         }         
         for (FemNode3d n : myNodes) {
            n.zeroStressStrain();
         }
         // paranoid ... should already be invalid:
         invalidateStressAndStiffness();
         // not sure what we cleared the activeNodes ...
         // myActiveNodes = null;

         // invalidate display meshes for any cut planes
         for (FemCutPlane cutplane : myCutPlanes) {
            cutplane.invalidateMesh();
         }
         updateStressStrainRenderFlags();
      }
      // make sure we update values in div matrix, if needed
      myHardIncompUpdateTime = -1;
      super.recursivelyInitialize(t, level);

      // embedded surfaces
      myMeshList.updateSlavePos();
   }

   /* --- Hard Incompressibility Methods --- */
   
   /**
    * Computes the average deformation gradient for an element.
    */
   protected void computeAvgGNx(FemElement3d e) {

      IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
      IntegrationData3d[] idata = e.getIntegrationData();

      MatrixBlock[] constraints = null;

      constraints = e.getIncompressConstraints();
      for (int i = 0; i < e.myNodes.length; i++) {
         constraints[i].setZero();
      }

      Matrix3d invJ = new Matrix3d();
      e.setInverted(false);
      for (int k = 0; k < ipnts.length; k++) {
         IntegrationPoint3d pt = ipnts[k];
         double detJ = pt.computeInverseJacobian(invJ, e.myNodes);
         if (detJ <= 0) {
            e.setInverted(true);
         }
         double dv = detJ * pt.getWeight();
         Vector3d[] GNx = pt.updateShapeGradient(invJ);

         double[] H = pt.getPressureWeights().getBuffer();
         for (int i = 0; i < e.myNodes.length; i++) {
            FemUtilities.addToIncompressConstraints(
               constraints[i], H, GNx[i], dv);
         }
      }
   }

   /**
    * Updates the divergence matrix. Returns true if the matrix
    * was recreated.
    */
   private void updateHardIncompInfo(double time) {

      // Used to do this only once per simulation step, using
      //
      // if (time != myHardIncompUpdateTime) {
      //    myHardIncompUpdateTime = time;
      //    ... compute ...
      // }
      //
      // as a control. However, this meant that it would be necessary to store
      // the computed data as state, in order to ensure numerical repeatable
      // results under save/load state. Instead, we now call this every time
      // that updateConstraints() is called within the integrator (typically
      // twice for most single step integrators, during both position and
      // velocity corrections). It turns out that this is not significantly
      // slower than just doing it once (for position corrections). For a
      // 10x10x10 cube with 5000 tets and NODAL incompressibility, doing the
      // update twice adds about 2.5 msec to a 91 msec solve time, or about 3%.
      // Similar differences were noted for a 10x10x10 hex grid with ELEMENT
      // incompressibility: Twice per cycle computed at 114, once per cycle at
      // around 110.
      if (!myHardIncompConfigValidP) {
         configureHardIncomp();
      }
      if (getHardIncompMethod() == IncompMethod.NODAL) {
         updateHardNodalIncompInfo(myDg, time);
      }
      else if (getHardIncompMethod() == IncompMethod.ELEMENT) {
         updateHardElementIncompInfo(myDg, time);
      }
      else {
         throw new IllegalArgumentException(
            "unsupported hard incompress method " + getHardIncompMethod());
      }
   }

   /**
    * Update the blocks uses in the incompressibility constraint matrices.
    * These are stored in the myDviBlk fields of each FemNodeNeighbor.
    * Derivative values for inactive nodes are stored in b.
    */
   private void updateHardNodalIncompInfo(VectorNd b, double time) {
      b.setZero();
      for (FemNode3d n : myNodes) {
         if (n.getIncompressIndex() != -1) {
            for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
               nbr.myDivBlk.setZero();
            }
         }
      }
      
      int idx;
      Matrix3d invJ = new Matrix3d();
      for (FemElement3d e : myElements) {
         FemNode3d[] enodes = e.getNodes();
         double dg = 0;
         if (e instanceof TetElement) {
            TetElement tet = (TetElement)e;
            tet.getAreaWeightedNormals(myNodalConstraints);
            for (int i = 0; i < 4; i++) {
               myNodalConstraints[i].scale(-1 / 12.0);
            }
            
            for (int i=0; i<enodes.length; ++i) {
               FemNode3d n = enodes[i];
               if ((idx = n.getIncompressIndex()) != -1) {
                  for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                     FemNode3d nnode = nbr.myNode;
                     int j = e.getLocalNodeIndex(nnode);
                     if (j != -1) {
                        nbr.myDivBlk.scaledAdd(1, myNodalConstraints[j]);
                     }
                  }
                  b.add(idx, dg);
               }
            }
         } else if (e.integrationPointsMapToNodes()) {
            for (int i = 0; i < enodes.length; i++) {
               IntegrationPoint3d pt = e.getIntegrationPoints()[i];
               IntegrationData3d dt = e.getIntegrationData()[i];
               double detJ = pt.computeInverseJacobian (invJ, e.myNodes);
               double dv = detJ * pt.getWeight();
               Vector3d[] GNx = pt.updateShapeGradient(invJ);
               FemNode3d n = enodes[i];
               if ((idx = n.getIncompressIndex()) != -1) {
                  for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                     FemNode3d nnode = nbr.myNode;
                     int j = e.getLocalNodeIndex(nnode);
                     if (j != -1) {
                        nbr.myDivBlk.scaledAdd(dv, GNx[j]);
                     }
                  }
                  b.add(idx, dg);
               }
            }
         } else if (e.integrationPointsInterpolateToNodes()){

            // compute constaints based on shape weights
            IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
            IntegrationData3d[] idata = e.getIntegrationData();

            // sum over integration points
            for (int k=0; k<ipnts.length; ++k) {
               VectorNd N = ipnts[k].getShapeWeights();

               IntegrationPoint3d pt = ipnts[k];
               IntegrationData3d dt = idata[k];
               double detJ = pt.computeInverseJacobian (invJ, e.myNodes);
               double dv = detJ * pt.getWeight();
               Vector3d[] GNx = pt.updateShapeGradient(invJ);
               
               // XXX map to nearest node
               int maxIdx = N.maxIndex ();
               FemNode3d n = enodes[maxIdx];
               // sum over nodes
               if ((idx = n.getIncompressIndex()) != -1) {
                  for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                     FemNode3d nnode = nbr.myNode;
                     int j = e.getLocalNodeIndex(nnode);
                     if (j != -1) {
                        // if (isControllable (nnode)) {
                        nbr.myDivBlk.scaledAdd(dv, GNx[j]);
                        // }
                     }
                  }
                  b.add(idx, dg);
               }
            } // loop through ipnts
      
         } // type of element for nodal incompressibility
      } // looping through elements
      
   }

   private void updateHardElementIncompInfo(VectorNd b, double time) {
      int ci = 0;

      IncompMethod softIncomp = getSoftIncompMethod();
      b.setZero();

      for (FemElement3d e : myElements) {
         if (e.getIncompressIndex() != -1) {
            if (softIncomp != IncompMethod.ELEMENT ||
               !getElementMaterial(e).isIncompressible() ||
               time == 0) {
               // need to do this at time=0 since stresses may not have been
               // computed yet
               computeAvgGNx(e);
            }
            for (int k = 0; k < e.numPressureVals(); k++) {
               b.set(ci++, 0);
            }
         }
      }
   }

   private void configureHardIncomp() {
      if (!hasActiveNodes()) {
         return;
      }
      IncompMethod method = getHardIncompMethod();
      if (method == IncompMethod.NODAL) {
         configureHardNodalIncomp();
      }
      else if (method == IncompMethod.ELEMENT) {
         configureHardElementIncomp();
      }
      else {
         throw new IllegalArgumentException(
            "unsupported hard incompressibility method " + method);
      }
      myDg = new VectorNd(myNumIncompressConstraints);
      myHardIncompConfigValidP = true;
   }

   /* --- Soft Incompressibility Methods --- */
   
   private boolean myWarnedOnNodalIncompBulkModulus = false;
   private String myNodalIncompBulkModulusWarning = 
      "WARNING: bulkModulus can only be attached to a ScalarFemNodalField "+
      "when softIncompMethod==NODAL; ignoring the field";
   
   /**
    * Helper class to determine the bulk modulus at a node when
    * it is attached to a ScalarFieldFunction. The problem is that
    * FieldPointFunctions are intended for integration points but not
    * nodes, and so we need to hack things a bit.
    */
   private class BulkModulusExtractor {
      double myK;
      ScalarNodalField myField;
      ScalarFieldComponent myBMField;
      NodalFieldPoint myFpnt;
      
      BulkModulusExtractor (IncompressibleMaterialBase imat) {
         myK = imat.getBulkModulus();
         myBMField = imat.getBulkModulusField();
         if (myBMField != null) {
            ScalarFieldComponent field = imat.getBulkModulusField();
            if (field != null) {
               if (field instanceof ScalarNodalField) {
                  myField = (ScalarNodalField)field;
               }
               else if (!myWarnedOnNodalIncompBulkModulus) {
                  System.out.println (myNodalIncompBulkModulusWarning);
                  myBMField = null;
                  myWarnedOnNodalIncompBulkModulus = true;
               }
            }
            else {
               myFpnt = new NodalFieldPoint();
            }
         } 
      }
      
      double getBulkModulus (FemNode3d node) {
         if (myBMField == null) {
            return myK;
         }
         else if (myField != null) {
            return myField.getValue (node.getNumber());
         }
         else {
            myFpnt.setNode (node);
            return myBMField.getValue (myFpnt);
         }
         
      }
   }

   private void updateNodalPressures(IncompressibleMaterialBase imat) {

      for (FemNode3d n : myNodes) {
         n.myVolume = 0;
      }
      for (FemElement3d e : myElements) {
         if (getElementMaterial(e).isIncompressible()) {
            FemNode3d[] nodes = e.myNodes;
            if (e instanceof TetElement) {
               double vol = e.getVolume();
               for (int i = 0; i < nodes.length; i++) {
                  nodes[i].myVolume += vol / 4;
               }
            }
            else if (e.integrationPointsMapToNodes()) {
               IntegrationData3d[] idata = e.getIntegrationData();
               for (int i = 0; i < nodes.length; i++) {
                  nodes[i].myVolume += idata[i].getDv();
               }
            }
            else if (e.integrationPointsInterpolateToNodes()){ 
               
               // XXX map ipnts to nearest node
               IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
               IntegrationData3d[] idata = e.getIntegrationData();
               for (int k=0; k<ipnts.length; ++k) {
                  VectorNd N = ipnts[k].getShapeWeights();
                  int maxIdx = N.maxIndex ();
                  nodes[maxIdx].myVolume += idata[k].getDv();
               }
            }
         }
      }
      BulkModulusExtractor bulkEx = new BulkModulusExtractor(imat);
      for (FemNode3d n : myNodes) {
         if (volumeIsControllable(n)) {
            double K = bulkEx.getBulkModulus(n);
            n.myPressure =
               imat.getEffectivePressure(K, n.myVolume / n.myRestVolume);
         }
         else {
            n.myPressure = 0;
         }
      }
   }
   
   protected void computePressuresAndRinv(
      FemElement3d e, IncompressibleMaterialBase imat, FemDeformedPoint dpnt) {
      computePressuresAndRinv (
         e, imat, dpnt, myPressures, myAvgDetFs, myRinv);
   }

   protected void computePressuresAndRinv(
      FemElement3d e, IncompressibleMaterialBase imat, FemDeformedPoint dpnt,
      VectorNd myPressures, VectorNd myAvgDetFs, MatrixNd myRinv) {

      int npvals = e.numPressureVals();

      myRinv.setSize(npvals, npvals);
      myPressures.setSize(npvals);
      myAvgDetFs.setSize(npvals);

      double[] pbuf = myPressures.getBuffer();
      double[] jbuf = myAvgDetFs.getBuffer();
      double restVol = e.getRestVolume();
      double K;
      if (imat.getBulkModulusField() != null) {
         int widx = e.numAllIntegrationPoints()-1; // warping point index
         dpnt.setCoordsOnly (e.getWarpingPoint(), e.getWarpingData(), e, widx); 
         K = imat.getBulkModulus(dpnt);
      }
      else {
         K = imat.getBulkModulus();
      }
      
      if (npvals > 1) {
         myPressures.setZero();
         myAvgDetFs.setZero();
         IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
         IntegrationData3d[] idata = e.getIntegrationData();

         if (imat.getBulkPotential() != BulkPotential.QUADRATIC) {
            myRinv.setZero();
         }
         for (int k = 0; k < ipnts.length; k++) {
            IntegrationPoint3d pt = ipnts[k];
            double detJ0 = idata[k].getDetJ0();
            double detJ = pt.computeJacobianDeterminant(e.getNodes())/detJ0;
            double dV = detJ0 * pt.getWeight();
            double[] H = pt.getPressureWeights().getBuffer();
            double pv = imat.getEffectivePressure(K, detJ) * dV;
            for (int i = 0; i < npvals; i++) {
               pbuf[i] += H[i] * pv;
               jbuf[i] += H[i] * detJ * dV;
            }
            if (imat.getBulkPotential() != BulkPotential.QUADRATIC) {
               double mod = imat.getEffectiveModulus(K, detJ);
               for (int i = 0; i < npvals; i++) {
                  for (int j = 0; j < npvals; j++) {
                     myRinv.add(i, j, H[i] * H[j] * mod * dV);
                  }
               }
            }
         }
         Matrix W = e.getPressureWeightMatrix();
         W.mul(myPressures, myPressures);
         myPressures.scale(1 / restVol);
         W.mul(myAvgDetFs, myAvgDetFs);
         myAvgDetFs.scale(1 / restVol);
         if (imat.getBulkPotential() == BulkPotential.QUADRATIC) {
            myRinv.set(W);
            myRinv.scale(K/restVol);
         }
         else {
            // optimize later
            MatrixNd Wtmp = new MatrixNd(W);
            Wtmp.scale(1.0 / restVol);
            myRinv.mul(Wtmp);
            myRinv.mul(Wtmp, myRinv);
         }
      }
      else {
         double Jpartial = e.myVolumes[0] / e.myRestVolumes[0];
         pbuf[0] = (imat.getEffectivePressure(K, Jpartial) +
            0 * e.myLagrangePressures[0]);
         jbuf[0] = Jpartial;
         myRinv.set(0, 0, imat.getEffectiveModulus(K, Jpartial) / restVol);
      }
   }
   
   private void updateNodalRestVolumes() {

      for (FemNode3d n : myNodes) {
         n.myRestVolume = 0;
      }
      for (FemElement3d e : myElements) {
         if (getElementMaterial(e).isIncompressible()) {
            FemNode3d[] nodes = e.myNodes;
            if (e instanceof TetElement) {
               double vol = e.getRestVolume();
               for (int i = 0; i < nodes.length; i++) {
                  nodes[i].myRestVolume += vol / 4;
               }
            }
            else if (e.integrationPointsMapToNodes()) {
               IntegrationData3d[] idata = e.getIntegrationData();
               IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
               for (int i = 0; i < nodes.length; i++) {
                  nodes[i].myRestVolume +=
                     ipnts[i].myWeight * idata[i].myDetJ0;
               }
            }
            else if (e.integrationPointsInterpolateToNodes()) {
               // XXX map ipnt to closest node
               IntegrationData3d[] idata = e.getIntegrationData();
               IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
               for (int k=0; k<ipnts.length; ++k) {
                  VectorNd N = ipnts[k].getShapeWeights();
                  int maxIdx = N.maxIndex ();
                  nodes[maxIdx].myRestVolume +=
                        ipnts[k].getWeight()* idata[k].getDetJ0();
               }
            }
         }
      }
      myNodalRestVolumesValidP = true;
   }

   private void computeNodalIncompressibility(
      IncompressibleMaterialBase imat, Matrix6d D) {

      BulkModulusExtractor bulkEx = new BulkModulusExtractor(imat);
      for (FemNode3d n : myNodes) {
         if (volumeIsControllable(n)) {
            double restVol = n.myRestVolume;
            double K = bulkEx.getBulkModulus(n);
            double kp = 
               imat.getEffectiveModulus(K, n.myVolume / restVol) / restVol;
            if (kp != 0) {
               for (FemNodeNeighbor nbr_i : getNodeNeighbors(n)) {
                  int bi = nbr_i.myNode.getLocalSolveIndex();
                  for (FemNodeNeighbor nbr_j : getNodeNeighbors(n)) {
                     int bj = nbr_j.myNode.getLocalSolveIndex();
                     if (!mySolveMatrixSymmetricP || bj >= bi) {
                        FemNodeNeighbor nbr =
                           nbr_i.myNode.getNodeNeighbor(nbr_j.myNode);
                        if (nbr == null) {
                           nbr =
                              nbr_i.myNode.getIndirectNeighbor(nbr_j.myNode);
                        }
                        if (nbr == null) {
                           throw new InternalErrorException(
                              "No neighbor block at bi=" + bi + ", bj=" + bj);
                        }
                        else {
                           nbr.addDilationalStiffness(
                              kp, nbr_i.myDivBlk, nbr_j.myDivBlk);
                        }

                     }
                  }
               }
            }
         }
      }
   }

   /* --- Force and Solve Matrix Methods --- */

   private void printNodeNeighborDirStructure() {

      int nn = myNodes.size();
      boolean[][] set = new boolean[nn][nn];

      for (FemNode3d n : myNodes) {
         for (FemNodeNeighbor nbr : n.getNodeNeighbors()) {
            if (nbr.hasDirectorStorage()) {
               set[n.getNumber()][nbr.myNode.getNumber()] = true;
            }
         }
      }
      for (int i=0; i<nn; i++) {
         System.out.print (myNodes.get(i).hasDirector() ? "d " : "  ");
         for (int j=0; j<nn; j++) {
            System.out.print (set[i][j] ? "x " : "  ");
         }
         System.out.println ("");
      }
   }      

   public void invalidateStressAndStiffness() {
      super.invalidateStressAndStiffness();
      // should invalidate matrices for incompressibility here. However, at the
      // moment these are being rebuilt for each calculation anyway
   }
   
   @Override
   protected void updateNodeForces(double t) {
      if (!myStressesValidP) {
         updateStressAndStiffness();
      }
      boolean hasGravity = !myGravity.equals(Vector3d.ZERO);
      Vector3d fk = new Vector3d(); // stiffness force
      Vector3d fd = new Vector3d(); // damping force
      Vector3d md = new Vector3d(); // mass damping (used with attached frames)

      if (hasGravity && myUseConsistentMass) {
         for (FemElement3dBase e : myAllElements) {
            e.addConsistentGravity (myGravity);
         }
      }

      // gravity, internal and mass damping
      for (FemNode3d n : myNodes) {
         if (hasGravity && !myUseConsistentMass) {
            n.addScaledForce(n.getMass(), myGravity);
         }
         if (n.hasDirector()) {
            BackNode3d b = n.getBackNode();
            n.subForce (n.myInternalForce);
            b.subForce (b.myInternalForce);
            fd.setZero();
            fk.setZero(); // use fk to store stiffness damping for back node
            if (myStiffnessDamping != 0) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                  nbr.addStiffnessDampingForce (fd, fk);
               }
               fd.scale(myStiffnessDamping);
               fk.scale(myStiffnessDamping);
            }
            fd.scaledAdd(myMassDamping * n.getMass(), n.getVelocity(), fd);
            fk.scaledAdd(myMassDamping * b.getMass(), b.getVelocity(), fk);
            n.subForce (fd);
            b.subForce (fk);
         }
         else {
            fk.set(n.myInternalForce);
            fd.setZero();
            if (myStiffnessDamping != 0) {
               // TODO: check that was want to use local velocity for
               // stiffness damping if we are frame relative
               for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                  nbr.addDampingForce(fd);
               }
               // used for soft nodal-based incompressibilty:
               for (FemNodeNeighbor nbr : getIndirectNeighbors(n)) {
                  nbr.addDampingForce(fd);
               }
               fd.scale(myStiffnessDamping);
            }
            if (usingAttachedRelativeFrame()) {
               // apply damping in world coordinates since the nodes may not 
               // even be moving in local coordinates.
               //
               // TODO This also means that the frame terms in the stiffness 
               // matrix need to be updated. (The NodeFrameNode attachments
               // won't do this since damping is assumed to be handled
               // internally by the FemModel.) For mass damping, the solve
               // matrix update is simple and takes the form 
               //
               // M' = d G^t G
               //
               // where d is the mass damping and G is the constraint matrix 
               // for a NodeFramNode attachment. If R is the frame rotation
               // and lw is the frame node coordinate rotated into world
               // coordinates, then for each node, G = [ -I  [lw] -R ] and
               // the update is
               //
               // [  I     -[lw]       R     ]
               // [ [lw] -[lw][lw]  [lw] R^T ]
               // [  R^T  -R^T[lw]     I     ]
               //
               md.scale (myMassDamping*n.getMass(), n.getVelocity());
               n.subForce (md);
               fk.add (fd);
               fk.negate();
               n.addLocalForce (fk);
            }
            else {
               if (myUseConsistentMass) {
                  for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                     fd.scaledAdd(
                        myMassDamping*nbr.myMass00, 
                        nbr.myNode.getVelocity(), fd);                     
                  }
               }
               else {
                  fd.scaledAdd(myMassDamping * n.getMass(), n.getVelocity(), fd);
               }
               n.subForce(fk);
               n.subForce(fd);             
            }
         }
      }
   }

   /**
    * Updates the stresses and internal forces for this model, without
    * computing the stiffness. See {@link #updateStressAndStiffness(boolean)}.
    */
   public void updateStress() {
      updateStressAndStiffness (/*computeStiffness=*/false);
   }

   /**
    * Updates the stresses, internal forces and stiffness for this model. See
    * {@link #updateStressAndStiffness(boolean)}.
    */
   public void updateStressAndStiffness() {
      updateStressAndStiffness (/*computeStiffness=*/true);
   }

   /**
    * Updates the stresses and internal forces for this model, and optionally
    * the stiffness. If {@code computeStiffness} is {@code false}, the
    * material tangents and stiffness blocks are not computed, and the
    * stiffness is not marked as valid, so that it will be computed if
    * later required by {@link #addPosJacobian} or {@link #addVelJacobian}.
    *
    * @param computeStiffness if {@code true}, compute the stiffness as well
    */
   protected void updateStressAndStiffness (boolean computeStiffness) {
      if (profileStressAndStiffness) {
         timerStart();
      }
      // allocate or deallocate nodal incompressibility blocks
      setNodalIncompBlocksAllocated (getSoftIncompMethod()==IncompMethod.NODAL);

      // clear existing internal forces and maybe stiffnesses
      forNodeRange ((lo, hi) -> {
         for (int i=lo; i<hi; i++) {
            FemNode3d n = myNodes.get(i);
            n.myInternalForce.setZero();
            if (n.myBackNode != null) {
               n.myBackNode.myInternalForce.setZero();
            }
            if (computeStiffness && !myStiffnessesValidP) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                  nbr.zeroStiffness();
               }
               // used for soft nodal-based incompressibilty:
               for (FemNodeNeighbor nbr : getIndirectNeighbors(n)) {
                  nbr.zeroStiffness();
               }
            }
            n.zeroStressStrain();
         }
      });
      long t0 = (phaseTimes != null ? System.nanoTime() : 0);
      updateVolume();
      long t1 = (phaseTimes != null ? System.nanoTime() : 0);

      IncompMethod softIncomp = getSoftIncompMethod();

      if (softIncomp == IncompMethod.NODAL) {
         if (!myNodalRestVolumesValidP) {
            updateNodalRestVolumes();
         }
         setNodalIncompConstraintsAllocated(true);
         updateNodalPressures((IncompressibleMaterialBase)myMaterial);
         if (computeStiffness) {
            for (FemNode3d n : myNodes) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                  nbr.myDivBlk.setZero();
               }
            }
         }
      }

      // material tangent storage; null if the stiffness is not needed
      Matrix6d D = (computeStiffness ? new Matrix6d() : null);
      boolean checkStability = (computeStiffness && checkTangentStability);
      // compute new forces as well as stiffness matrix if warping is enabled

      clearElementConditionInfo();

      double mins = Double.MAX_VALUE;
      FemElement3dBase minE = null;

      ArrayList<FemMaterial> amats = getAugmentingMaterials();

      long t2 = (phaseTimes != null ? System.nanoTime() : 0);
      myElementStressParallelP =
         (useParallelAssembly && !checkStability &&
          canComputeElementStressInParallel (amats, computeStiffness));
      if (myElementStressParallelP) {
         computeElementStressInParallel (amats, softIncomp, computeStiffness);
      }
      else {
         for (FemElement3d e : myElements) {
            FemMaterial mat = getElementMaterial(e);
            computeStressAndStiffness(e, mat, amats, D, softIncomp);
            if (checkStability) {
               double s = checkMatrixStability(D);
               if (s < mins) {
                  mins = s;
                  minE = e;
               }
            }
         }
      }
      if (!myElementStressParallelP) {
         // shell elements are included in the parallel computation
         for (ShellElement3d e : myShellElements) {
            FemMaterial mat = getElementMaterial(e);
            if (e.getElementClass() == ElementClass.SHELL) {
               computeShellStressAndStiffness(e, mat, amats, D);
            }
            else {
               computeMembraneStressAndStiffness(e, mat, amats, D);
            }
            if (checkStability) {
               double s = checkMatrixStability(D);
               if (s < mins) {
                  mins = s;
                  minE = e;
               }
            }
         }
      }
      long t3 = (phaseTimes != null ? System.nanoTime() : 0);

      // incompressibility
      if (computeStiffness && (softIncomp == IncompMethod.NODAL) && 
          myMaterial != null && myMaterial.isIncompressible()) {
         computeNodalIncompressibility(
            (IncompressibleMaterialBase)myMaterial, D);
      }

      if (checkStability && minE != null) {
         System.out.println("min s=" + mins + ", element " + minE.getNumber());
      }

      if (myNumInverted > 0) {
         if (myWarnOnInvertedElems) {
            System.out.println(
               "Warning: " + myNumInverted + " inverted elements; min detJ=" +
                  myMinDetJ + ", element " + 
                  ComponentUtils.getPathName(myMinDetJElement));
         }
         if (myAbortOnInvertedElems) {
            throw new NumericalException("Inverted elements");
         }
      }

      long t4 = (phaseTimes != null ? System.nanoTime() : 0);
      if (computeStiffness && !myStiffnessesValidP && mySolveMatrixSymmetricP) {
         // Each transposed neighbor is set only by the node with the lower
         // solve index, so this can be done in parallel
         forNodeRange ((lo, hi) -> {
            for (int i=lo; i<hi; i++) {
               FemNode3d n = myNodes.get(i);
               int bi = n.getLocalSolveIndex();
               if (bi != -1) {
                  for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                     int bj = nbr.myNode.getLocalSolveIndex();
                     if (bj > bi) {
                        FemNodeNeighbor nbrT = n.getTransposeNeighbor(nbr);
                        nbrT.setTransposedStiffness(nbr);
                     }
                  }
                  // used for soft nodal-based incompressibilty:
                  for (FemNodeNeighbor nbr : getIndirectNeighbors(n)) {
                     int bj = nbr.myNode.getLocalSolveIndex();
                     if (bj > bi) {
                        FemNodeNeighbor nbrT =
                           n.getTransposeIndirectNeighbor(nbr);
                        nbrT.setTransposedStiffness(nbr);
                     }
                  }
               }
            }
         });
      }

      if (phaseTimes != null) {
         long t5 = System.nanoTime();
         phaseTimes[0] += t1-t0; // volume
         phaseTimes[1] += t3-t2; // volumetric elements
         phaseTimes[2] += t5-t4; // transpose
      }
      if (myComputeStrainEnergy) {
         myStrainEnergy = collectStrainEnergy();
      }
      else {
         myStrainEnergy = 0;
      }
      if (computeStiffness) {
         myStiffnessesValidP = true;
      }
      myStressesValidP = true;
      if (profileStressAndStiffness) {
         timerStop("stressAndStiffness");
      }
   }

   /**
    * Records the fields bound to the materials checked for thread safety.
    */
   private static class MaterialCheck {
      // bound fields, as an identity-based set since fields could in
      // principle override equals()
      Set<FieldComponent> fields =
         Collections.newSetFromMap (new IdentityHashMap<>());
      // most recently checked material, to skip repeated checks when
      // consecutive elements share the same material
      FemMaterial lastMaterial = null;
      // most recently added field, to skip repeated set insertions when
      // many materials are bound to the same field
      FieldComponent lastField = null;
      // scratch list for collecting the fields of each material
      ArrayList<FieldComponent> matFields = new ArrayList<>();
      // one element for each combination of element class and ElementClass
      // (e.g., shell vs. membrane) encountered, used to initialize lazily
      // created class data
      ArrayList<FemElement3dBase> classElems = new ArrayList<>();
      FemElement3dBase lastClassElem = null;
   }

   /**
    * Determines if a material is thread safe. Any fields that its properties
    * are bound to are recorded in {@code checked} so that they can be
    * prepared for concurrent access.
    */
   private boolean isThreadSafe (FemMaterial mat, MaterialCheck checked) {
      if (mat == checked.lastMaterial) {
         return true;
      }
      if (!mat.isThreadSafe()) {
         return false;
      }
      ArrayList<FieldComponent> fields = checked.matFields;
      fields.clear();
      mat.collectFieldBindings (fields);
      for (int i=0; i<fields.size(); i++) {
         FieldComponent field = fields.get(i);
         if (field != checked.lastField) {
            checked.fields.add (field);
            checked.lastField = field;
         }
      }
      checked.lastMaterial = mat;
      return true;
   }

   /**
    * Estimates the relative amount of work needed to compute the stress, and
    * optionally the stiffness, for an element. The units are the same in
    * both cases (roughly 0.01-0.02 usec each), so that the same thresholds
    * can be used.
    *
    * <p>When the stiffness is computed, the work consists of a fixed
    * overhead, plus a term proportional to the number of node-node stiffness
    * blocks times the number of integration points (or a small constant
    * factor for linear materials, whose stiffness is precomputed and only
    * needs rotating). Shell elements have four 3 x 3 stiffness blocks per
    * node pair (since their nodes also have directors); membrane elements
    * have one.
    *
    * <p>When only the stress is computed, the work consists of a smaller
    * fixed overhead, plus a term proportional to the number of nodes times
    * the number of integration points (or a constant factor for linear
    * materials, whose cost is dominated by computing the warping rotation
    * and the nodal forces). Shell elements have twice the per-node cost,
    * since forces are also computed for the directors.
    */
   protected double estimateElementWork (
      FemElement3dBase e, FemMaterial mat, boolean computeStiffness) {
      int nn = e.numNodes();
      boolean shell = (e.getElementClass() == ElementClass.SHELL);
      if (computeStiffness) {
         int factor = (mat.isLinear() ? 3 : e.numIntegrationPoints());
         if (shell) {
            factor *= 4;
         }
         return 50 + nn*nn*factor;
      }
      else {
         int factor = (mat.isLinear() ? 5 : e.numIntegrationPoints());
         if (shell) {
            factor *= 2;
         }
         return 20 + nn*factor;
      }
   }

   /**
    * Determines if an auxiliary material is thread safe. Only the standard
    * element descriptors for auxiliary material and muscle bundles are
    * supported, in which case thread safety depends on the underlying
    * material. The descriptors' own computations only read shared data
    * (bundle materials and excitations), and each descriptor belongs to a
    * single element.
    */
   private boolean isAuxMaterialThreadSafe (
      AuxiliaryMaterial amat, MaterialCheck checked) {
      FemMaterial mat;
      if (amat.getClass() == MuscleElementDesc.class) {
         mat = ((MuscleElementDesc)amat).getEffectiveMuscleMaterial();
      }
      else if (amat.getClass() == AuxMaterialElementDesc.class) {
         mat = ((AuxMaterialElementDesc)amat).getEffectiveMaterial();
      }
      else {
         return false;
      }
      return mat == null || isThreadSafe (mat, checked);
   }

   /**
    * Determines whether the stresses (and optionally stiffnesses) for the
    * volumetric and shell elements can be computed using the colored
    * (parallel) element loop, and if so, prepares any fields bound to the
    * materials for concurrent access and sets {@code myElemChunkSize}. This
    * requires that all materials are thread safe, and that there is enough
    * estimated work, both overall and per element color. The decision does
    * not depend on the number of threads. The material check and work
    * estimates are cached, and recomputed only after {@link
    * #clearCachedMaterialData} has been called, which occurs whenever a
    * material or the model structure changes.
    *
    * @param amats augmenting materials for all elements
    * @param computeStiffness {@code true} if stiffnesses are to be computed
    * along with the stresses
    */
   protected boolean canComputeElementStressInParallel (
      ArrayList<FemMaterial> amats, boolean computeStiffness) {
      if (!myParallelCheckValid) {
         myParallelFields = null;
         myMaterialsThreadSafe = checkElementMaterials (amats);
         myParallelCheckValid = true;
      }
      if (!myMaterialsThreadSafe) {
         return false;
      }
      double work = (computeStiffness ? myStiffnessWork : myStressWork);
      if (work < MIN_PARALLEL_ELEM_WORK) {
         return false;
      }
      // Require at least two chunks per color on average, where the number
      // of chunks is limited by both the number of blocks and the work.
      // This does not depend on the number of threads, so that the
      // accumulation order (and hence the result) is the same for any
      // number of threads.
      ElementColoring coloring = getElementColoring();
      int ncolors = coloring.numColors();
      double blocksPerColor = coloring.numBlocks/(double)ncolors;
      double chunksPerColor =
         Math.min (blocksPerColor, work/ncolors/ELEM_CHUNK_WORK);
      if (chunksPerColor < 2) {
         return false;
      }
      // chunk size is given in blocks
      double blockWork = work/coloring.numBlocks;
      myElemChunkSize =
         Math.max (1, (int)Math.ceil (ELEM_CHUNK_WORK/blockWork));
      // prepare bound fields (e.g., fill caches) so that queries from
      // multiple threads only read them. Needed on every call since
      // field values may have changed.
      for (FieldComponent field : myParallelFields) {
         field.updateForConcurrentAccess();
      }
      return true;
   }

   /**
    * Checks whether all the materials used by the volumetric and shell
    * elements are thread safe. As side effects, the estimated total element
    * work with and without stiffness computation is stored in {@code
    * myStiffnessWork} and {@code myStressWork}, and if the materials are
    * thread safe, {@code myParallelFields} is set to the fields bound to the
    * materials and static data associated with each element class is
    * initialized (so that it will not be lazily initialized from multiple
    * threads).
    */
   private boolean checkElementMaterials (ArrayList<FemMaterial> amats) {

      myStiffnessWork = 0;
      myStressWork = 0;
      int nelems = myElements.size() + myShellElements.size();
      if (nelems == 0) {
         return false;
      }
      MaterialCheck checked = new MaterialCheck();
      if (amats != null) {
         for (FemMaterial amat : amats) {
            if (!isThreadSafe (amat, checked)) {
               return false;
            }
         }
      }
      double stiffnessWork = 0;
      double stressWork = 0;
      int nvol = myElements.size();
      for (int k=0; k<nelems; k++) {
         FemElement3dBase e = getColoredElement (k, nvol);
         FemMaterial mat = getElementMaterial(e);
         if (!isThreadSafe (mat, checked)) {
            return false;
         }
         stiffnessWork += estimateElementWork (e, mat, true);
         stressWork += estimateElementWork (e, mat, false);
         if (!sameElementKind (e, checked.lastClassElem)) {
            boolean found = false;
            for (FemElement3dBase ce : checked.classElems) {
               if (sameElementKind (e, ce)) {
                  found = true;
                  break;
               }
            }
            if (!found) {
               checked.classElems.add (e);
            }
            checked.lastClassElem = e;
         }
         if (e.numAugmentingMaterials() > 0) {
            for (FemMaterial amat : e.getAugmentingMaterials()) {
               if (!isThreadSafe (amat, checked)) {
                  return false;
               }
            }
         }
         if (e.myAuxMaterials != null) {
            // access list directly, since getAuxiliaryMaterials() copies it
            for (int i=0; i<e.myAuxMaterials.size(); i++) {
               if (!isAuxMaterialThreadSafe (e.myAuxMaterials.get(i), checked)) {
                  return false;
               }
            }
         }
      }
      myStiffnessWork = stiffnessWork;
      myStressWork = stressWork;
      for (FemElement3dBase e : checked.classElems) {
         initializeLazyElementData (e);
      }
      myParallelFields =
         checked.fields.toArray (new FieldComponent[checked.fields.size()]);
      return true;
   }

   /**
    * Computes the volumes of the volumetric elements, in parallel if {@link
    * #useParallelAssembly} is {@code true}.
    *
    * @param returnDetJs if {@code true}, return the minimum Jacobian
    * determinant for each element
    * @return minimum Jacobian determinants, if requested
    */
   protected double[] computeElementVolumes (boolean returnDetJs) {
      int nelems = myElements.size();
      double[] detJs = (returnDetJs ? new double[nelems] : null);
      int minChunk = VOLUME_CHUNK_SIZE;
      if (useParallelAssembly &&
          ParallelLoop.numChunks (nelems, minChunk) > 1) {
         initializeLazyElementClassData();
         ParallelLoop.forRange (nelems, minChunk, (lo, hi) -> {
            for (int k=lo; k<hi; k++) {
               double detJ = myElements.get(k).computeVolumes();
               if (detJs != null) {
                  detJs[k] = detJ;
               }
            }
         });
      }
      else {
         for (int k=0; k<nelems; k++) {
            double detJ = myElements.get(k).computeVolumes();
            if (detJs != null) {
               detJs[k] = detJ;
            }
         }
      }
      return detJs;
   }

   @Override
   protected double computeVolume() {
      // compute element volumes (possibly in parallel), then sum them
      // serially in the same order as getAllElements()
      computeElementVolumes (/*returnDetJs=*/false);
      double volume = 0;
      for (FemElement3d e : myElements) {
         volume += e.getVolume();
      }
      for (ShellElement3d e : myShellElements) {
         e.computeVolumes();
         volume += e.getVolume();
      }
      return volume;
   }

   /**
    * Initializes lazily created element data for one element of each
    * volumetric element class, so that static data shared by all elements
    * of that class will not be lazily created from multiple threads.
    */
   protected void initializeLazyElementClassData() {
      Class<?> lastClass = null;
      ArrayList<Class<?>> eclasses = new ArrayList<>();
      for (FemElement3d e : myElements) {
         Class<?> eclass = e.getClass();
         if (eclass != lastClass) {
            if (!eclasses.contains (eclass)) {
               eclasses.add (eclass);
               initializeLazyElementData (e);
            }
            lastClass = eclass;
         }
      }
   }

   /**
    * Initializes element data that might otherwise be lazily created,
    * including static data shared by all elements of the same class.
    */
   private void initializeLazyElementData (FemElement3dBase e) {
      e.getIntegrationPoints();
      e.getIntegrationData();
      e.getWarpingPoint();
      e.getWarpingData();
      if (e instanceof FemElement3d) {
         ((FemElement3d)e).getPressureWeightMatrix();
      }
      e.getNodalAveragingMatrix();
   }

   /**
    * Queries whether two elements have the same class and element class
    * (e.g., shell vs. membrane), and hence share the same static data.
    */
   private static boolean sameElementKind (
      FemElement3dBase e0, FemElement3dBase e1) {
      return (e1 != null && e0.getClass() == e1.getClass() &&
              e0.getElementClass() == e1.getElementClass());
   }

   /**
    * Computes the stresses and stiffnesses for the volumetric and shell
    * elements using the element block coloring. Colors are processed in
    * sequence, and the blocks within each color are processed in parallel
    * (if more than one thread is available), with the elements within each
    * block processed in order. Since blocks of the same color share no
    * nodes, nodal forces and stiffness blocks can be accumulated without
    * conflict, and the accumulation order is the same for any number of
    * threads.
    */
   protected void computeElementStressInParallel (
      ArrayList<FemMaterial> amats, IncompMethod softIncomp,
      boolean computeStiffness) {

      ElementColoring coloring = getElementColoring();
      int nvol = coloring.numVolElems;
      for (int c=0; c<coloring.numColors(); c++) {
         int[] elems = coloring.elems[c];
         int[] offs = coloring.offs[c];
         ParallelLoop.forRange (
            coloring.numBlocks(c), myElemChunkSize, (lo, hi) -> {
            StressScratch scratch = new StressScratch();
            Matrix6d D = (computeStiffness ? new Matrix6d() : null);
            for (int k=offs[lo]; k<offs[hi]; k++) {
               int idx = elems[k];
               if (idx < nvol) {
                  FemElement3d e = myElements.get(idx);
                  computeStressAndStiffness (
                     e, getElementMaterial(e), amats, D, softIncomp, scratch);
               }
               else {
                  ShellElement3d e = myShellElements.get(idx-nvol);
                  computeShellElementStressAndStiffness (
                     e, getElementMaterial(e), amats, D, scratch);
               }
            }
            mergeElementConditionInfo (scratch);
         });
      }
   }

   /**
    * Returns the element with index {@code k} in the combined ordering used
    * for element coloring, in which the {@code nvol} volumetric elements are
    * followed by the shell elements.
    */
   protected FemElement3dBase getColoredElement (int k, int nvol) {
      return (k < nvol ? myElements.get(k) : myShellElements.get(k-nvol));
   }

   /**
    * Returns the element block coloring, computing it if necessary. Block
    * colorings are first computed, using the maximum block size, for both the
    * element index order and a spatial order, and the order giving fewer
    * colors is chosen. Index order works well for structured meshes, while
    * spatial order is needed for meshes (such as those produced by tetgen)
    * whose element numbering is not spatially coherent. The block size is
    * then halved until there are at least {@link #MIN_BLOCKS_PER_COLOR}
    * blocks per color. The result does not depend on the number of threads.
    */
   protected ElementColoring getElementColoring() {
      ElementColoring coloring = myElementColoring;
      if (coloring == null ||
          coloring.numVolElems != myElements.size() ||
          coloring.numElems != myElements.size()+myShellElements.size()) {
         int bsize = Math.max (1, ELEM_BLOCK_SIZE);
         ElementColoring indexColoring =
            computeElementColoring (bsize, /*spatial=*/false);
         ElementColoring spatialColoring =
            computeElementColoring (bsize, /*spatial=*/true);
         if (spatialColoring.numColors() < indexColoring.numColors()) {
            coloring = spatialColoring;
         }
         else {
            coloring = indexColoring;
         }
         while (bsize > 1 &&
                coloring.numBlocks < MIN_BLOCKS_PER_COLOR*coloring.numColors()) {
            bsize /= 2;
            coloring = computeElementColoring (bsize, coloring.spatialOrder);
         }
         myElementColoring = coloring;
      }
      return coloring;
   }

   /**
    * Returns a string describing the element coloring (for diagnostics).
    */
   protected String getElementColoringInfo() {
      ElementColoring coloring = getElementColoring();
      return ("colors=" + coloring.numColors() +
              " blocks=" + coloring.numBlocks +
              " blockSize=" + coloring.blockSize +
              " order=" + (coloring.spatialOrder ? "spatial" : "index"));
   }

   /**
    * Returns element indices sorted by the Morton (Z-order) code of the
    * element centroids, which gives a spatially coherent ordering.
    */
   protected int[] computeSpatialElementOrder() {
      int nvol = myElements.size();
      int nelems = nvol + myShellElements.size();
      Point3d[] cents = new Point3d[nelems];
      Point3d pmin = new Point3d (Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE);
      Point3d pmax = new Point3d (-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE);
      for (int k=0; k<nelems; k++) {
         Point3d cent = new Point3d();
         getColoredElement(k, nvol).computeCentroid (cent);
         cents[k] = cent;
         pmin.min (cent);
         pmax.max (cent);
      }
      Vector3d range = new Vector3d();
      range.sub (pmax, pmin);
      double rmax = Math.max (range.maxElement(), 1e-300);
      long[] keys = new long[nelems];
      for (int k=0; k<nelems; k++) {
         long ix = (long)((cents[k].x-pmin.x)/rmax*1023.999);
         long iy = (long)((cents[k].y-pmin.y)/rmax*1023.999);
         long iz = (long)((cents[k].z-pmin.z)/rmax*1023.999);
         long code = 0;
         for (int b=0; b<10; b++) {
            code |= ((ix >> b) & 1L) << (3*b);
            code |= ((iy >> b) & 1L) << (3*b+1);
            code |= ((iz >> b) & 1L) << (3*b+2);
         }
         // pack code and index so a sort gives a deterministic order
         keys[k] = (code << 32) | k;
      }
      Arrays.sort (keys);
      int[] order = new int[nelems];
      for (int k=0; k<nelems; k++) {
         order[k] = (int)(keys[k] & 0xffffffffL);
      }
      return order;
   }

   /**
    * Computes a greedy block coloring of the volumetric and shell
    * elements. Elements (in the combined index order described for {@link
    * #getColoredElement}, or spatial order if {@code spatial} is {@code
    * true}) are divided
    * into consecutive blocks of size {@code blockSize}, which are then
    * colored using a bit mask for each node to record the colors of the
    * blocks that use it. Each mask consists of {@code nwords} 64-bit words,
    * and {@code nwords} is increased as needed.
    */
   protected ElementColoring computeElementColoring (
      int blockSize, boolean spatial) {
      int nvol = myElements.size();
      int nelems = nvol + myShellElements.size();
      int[] order;
      if (spatial) {
         order = computeSpatialElementOrder();
      }
      else {
         order = new int[nelems];
         for (int k=0; k<nelems; k++) {
            order[k] = k;
         }
      }
      int nblocks = (nelems+blockSize-1)/blockSize;
      int nnodes = myNodes.getNumberLimit();
      int nwords = 1;
      long[] nodeMasks = new long[nnodes*nwords];
      long[] bmask = new long[nwords];
      int[] bcolors = new int[nblocks];
      int[] ccounts = new int[64*nwords]; // number of blocks for each color
      int[] ecounts = new int[64*nwords]; // number of elements for each color
      int ncolors = 0;
      for (int b=0; b<nblocks; b++) {
         int k0 = b*blockSize;
         int k1 = Math.min (nelems, k0+blockSize);
         // find colors used by blocks adjacent to the block's nodes
         for (int w=0; w<nwords; w++) {
            bmask[w] = 0;
         }
         for (int k=k0; k<k1; k++) {
            for (FemNode3d n : getColoredElement(order[k], nvol).getNodes()) {
               int off = n.getNumber()*nwords;
               for (int w=0; w<nwords; w++) {
                  bmask[w] |= nodeMasks[off+w];
               }
            }
         }
         // find the first free color
         int c = -1;
         for (int w=0; w<nwords; w++) {
            if (bmask[w] != -1L) {
               c = 64*w + Long.numberOfTrailingZeros (~bmask[w]);
               break;
            }
         }
         if (c == -1) {
            // all colors used: add another word to the masks
            c = 64*nwords;
            long[] newMasks = new long[nnodes*(nwords+1)];
            for (int i=0; i<nnodes; i++) {
               for (int w=0; w<nwords; w++) {
                  newMasks[i*(nwords+1)+w] = nodeMasks[i*nwords+w];
               }
            }
            nwords++;
            nodeMasks = newMasks;
            bmask = new long[nwords];
            ccounts = Arrays.copyOf (ccounts, 64*nwords);
            ecounts = Arrays.copyOf (ecounts, 64*nwords);
         }
         for (int k=k0; k<k1; k++) {
            for (FemNode3d n : getColoredElement(order[k], nvol).getNodes()) {
               nodeMasks[n.getNumber()*nwords + c/64] |= (1L << (c%64));
            }
         }
         bcolors[b] = c;
         ccounts[c]++;
         ecounts[c] += k1-k0;
         ncolors = Math.max (ncolors, c+1);
      }
      ElementColoring coloring = new ElementColoring();
      coloring.elems = new int[ncolors][];
      coloring.offs = new int[ncolors][];
      for (int c=0; c<ncolors; c++) {
         coloring.elems[c] = new int[ecounts[c]];
         coloring.offs[c] = new int[ccounts[c]+1];
         ccounts[c] = 0;
         ecounts[c] = 0;
      }
      for (int b=0; b<nblocks; b++) {
         int c = bcolors[b];
         int k0 = b*blockSize;
         int k1 = Math.min (nelems, k0+blockSize);
         for (int k=k0; k<k1; k++) {
            coloring.elems[c][ecounts[c]++] = order[k];
         }
         coloring.offs[c][++ccounts[c]] = ecounts[c];
      }
      coloring.spatialOrder = spatial;
      coloring.numElems = nelems;
      coloring.numVolElems = nvol;
      coloring.numBlocks = nblocks;
      coloring.blockSize = blockSize;
      return coloring;
   }

   /**
    * Accumulate nodal stress and strain values for linear materials.
    */
   protected void accumulateLinearNodalStressStrain (
      FemElement3dBase e, ArrayList<FemMaterial> amats,
      StiffnessWarper3d warper, FemDeformedPoint dpnt, int needsStressStrain) {
      
      FemNode3d[] nodes = e.getNodes();
      FemMaterial mat = getElementMaterial (e);

      // estimate at warping point
      RotationMatrix3d R = warper.getRotation();
      IntegrationPoint3d wpnt = e.getWarpingPoint();
      IntegrationData3d wdata = e.getWarpingData();
            
      int widx = e.numAllIntegrationPoints()-1;
      dpnt.setFromIntegrationPoint (wpnt, wdata, R, e, widx);

      SymmetricMatrix3d tmp = new SymmetricMatrix3d();

      // compute nodal stress and/or energy density at wpnt
      boolean needsStress = 
         ((needsStressStrain & NEEDS_STRESS) != 0);
      boolean needsEnergy = 
         ((needsStressStrain & NEEDS_ENERGY) != 0);

      if (needsStress || needsEnergy) {
         SymmetricMatrix3d sigma = new SymmetricMatrix3d();
         double sed = 0;
         // compute linear stress
         if (mat.isLinear()) {
            if (needsStress) {
               mat.computeStressAndTangent (
                  tmp, /*D=*/null, dpnt, null, 0.0, null);
               sigma.add(tmp);
            }
            if (needsEnergy) {
               sed += mat.computeStrainEnergyDensity (dpnt, null, 0.0, null);
            }
         }
         if (amats != null) {
            for (FemMaterial amat : amats) {
               if (amat.isLinear()) {
                  if (needsStress) {
                     amat.computeStressAndTangent (
                        tmp, /*D=*/null, dpnt, null, 0.0, null);
                     sigma.add(tmp);
                  }
                  if (needsEnergy) {
                     sed += amat.computeStrainEnergyDensity (
                        dpnt, null, 0.0, null);
                  }
               }
            }
         }
         if (e.numAugmentingMaterials() > 0) {
            for (FemMaterial amat : e.getAugmentingMaterials()) {
               if (amat.isLinear()) {
                  if (needsStress) {
                     amat.computeStressAndTangent (
                        tmp, /*D=*/null, dpnt, null, 0.0, null);
                     sigma.add(tmp);
                  }
                  if (needsEnergy) {
                     sed += amat.computeStrainEnergyDensity (
                        dpnt, null, 0.0, null);
                  }
               }
            }
         }
         if (e.numAuxiliaryMaterials() > 0) {
            for (AuxiliaryMaterial amat : e.getAuxiliaryMaterials()) {
               if (amat.isLinear()) {
                  if (needsStress) {
                     amat.computeStressAndTangent (
                        tmp, /*D=*/null, dpnt, wpnt, wdata, null);
                     sigma.add(tmp);
                  }
                  if (needsEnergy) {
                     sed += amat.computeStrainEnergyDensity (
                        dpnt, wpnt, wdata, null);
                  }
               }
            }
         }
         // distribute stress or energy density to nodes that need it
         for (int i = 0; i < nodes.length; i++) {
            if (needsNodalStress() || nodes[i].getComputeStress()) {
               nodes[i].addScaledStress (
                  1.0/nodes[i].numAdjacentElements(), sigma);
            }
            if (needsNodalEnergy() || nodes[i].getComputeEnergyDensity()) {
               nodes[i].addEnergyDensity (
                  sed/nodes[i].numAdjacentElements());
            }
         }
         if (myComputeStrainEnergy) {
            e.addStrainEnergy (sed*e.getVolume());
         }       
      }

      if ((needsStressStrain & NEEDS_STRAIN) != 0) {
         SymmetricMatrix3d eps = new SymmetricMatrix3d();
         // Cauchy strain at warping point
         if (mat.isCorotated()) {
            // remove rotation from F
            eps.mulTransposeLeftSymmetric(R, dpnt.getF());
         } else {
            eps.setSymmetric(dpnt.getF());
         }
         eps.m00 -= 1;
         eps.m11 -= 1;
         eps.m22 -= 1;
         if (mat.isCorotated()) {
            // rotate eps back to world
            eps.mulLeftAndTransposeRight(R);
         }
         
         // distribute strain to nodes that need it
         for (int i = 0; i < nodes.length; i++) {
            if (needsNodalStrain() || nodes[i].getComputeStrain()) {
               nodes[i].addScaledStrain (
                  1.0 / nodes[i].numAdjacentElements(), eps);
            }
         }
      }
   }

   /**
    * Accumulates nodal stress and strain values for nonlinear materials.
    */
   protected void accumulateNonlinearNodalStressStrain (
      FemNode3d nodei, double a, SymmetricMatrix3d sigma, DoubleHolder sed,
      FemMaterial mat, FemDeformedPoint dpnt) {

      if (needsNodalStress() || nodei.getComputeStress()) {
         nodei.addScaledStress(
            a / nodei.numAdjacentElements(), sigma);
      }
      if (needsNodalEnergy() || nodei.getComputeEnergyDensity()) {
         nodei.addEnergyDensity (
            a*sed.value/nodei.numAdjacentElements());
      }
      // if base material non-linear and computing nodal strain 
      if ((needsNodalStrain() || nodei.getComputeStrain()) &&
         !mat.isLinear()) {
         SymmetricMatrix3d C = new SymmetricMatrix3d();
         mat.computeRightCauchyGreen(C,dpnt);
         C.m00 -= 1;
         C.m11 -= 1;
         C.m22 -= 1;
         C.scale(0.5);
         nodei.addScaledStrain(
            a / nodei.numAdjacentElements(), C);
      }
   }

   protected boolean areLinear (ArrayList<FemMaterial> mats) {
      if (mats != null) {
         for (FemMaterial amat : mats) {
            if (!amat.isLinear()) {
               return false;
            }
         }
      }
      return true;
   }

   protected boolean areInvertible (ArrayList<FemMaterial> mats) {
      if (mats != null) {
         for (FemMaterial amat : mats) {
            if (!amat.isInvertible()) {
               return false;
            }
         }
      }
      return true;
   }

   protected boolean areLinear (AuxiliaryMaterial[] mats) {
      if (mats != null) {
         for (AuxiliaryMaterial amat : mats) {
            if (!amat.isLinear()) {
               return false;
            }
         }
      }
      return true;
   }

   private int addStressAndTangent (
      SymmetricMatrix3d sigma, Matrix6d D, DoubleHolder sed,
      ArrayList<FemMaterial> mats, FemDeformedPoint dpnt,
      IntegrationData3d dt, int ks) {

      for (FemMaterial amat : mats) {
         SymmetricMatrix3d sigmaTmp = new SymmetricMatrix3d();
         // skip linear materials
         if (!amat.isLinear()) {
            MaterialStateObject state =
               (amat.hasState() ? dt.getStateObjects()[ks++] : null); 
            if (D != null) {
               Matrix6d Dtmp = new Matrix6d();
               amat.computeStressAndTangent (
                  sigmaTmp, Dtmp, dpnt, null, 0.0, state);
               D.add (Dtmp);
            }
            else {
               amat.computeStressAndTangent (
                  sigmaTmp, null, dpnt, null, 0.0, state);
            }
            sigma.add(sigmaTmp);
            if (sed != null) {
               sed.value += amat.computeStrainEnergyDensity (
                  dpnt, null, 0.0, state);
            }
         }
      }
      return ks;
   }

   private int addAuxStressAndTangent (
      SymmetricMatrix3d sigma, Matrix6d D, DoubleHolder sed,
      AuxiliaryMaterial[] mats, FemDeformedPoint dpnt,
      IntegrationPoint3d pt, IntegrationData3d dt, int ks) {

      for (AuxiliaryMaterial amat : mats) {
         SymmetricMatrix3d sigmaTmp = new SymmetricMatrix3d();
         // skip linear materials
         if (!amat.isLinear()) {
            MaterialStateObject state =
               (amat.hasState() ? dt.getStateObjects()[ks++] : null);
            if (D != null) {
               Matrix6d Dtmp = new Matrix6d();
               amat.computeStressAndTangent (
                  sigmaTmp, Dtmp, dpnt, pt, dt, state);
               D.add (Dtmp);
            }
            else {
               amat.computeStressAndTangent (
                  sigmaTmp, null, dpnt, pt, dt, state);
            }
            sigma.add(sigmaTmp);
            if (sed != null) {
               sed.value += amat.computeStrainEnergyDensity (
                  dpnt, pt, dt, state);
            }
         }
      }
      return ks;
   }

   private int needsStressStrain (FemElement3dBase e, boolean clearStrain) {
      int needsStressStrain = 0;
      for (FemNode3d n : e.myNodes) {
         if (n.getComputeStress()) {
            needsStressStrain |= NEEDS_STRESS;
         }
         if (n.getComputeStrain()) {
            needsStressStrain |= NEEDS_STRAIN;
         }
         if (n.getComputeEnergyDensity()) {
            needsStressStrain |= NEEDS_ENERGY;
         }
      }
      if (needsNodalStress()) {
         needsStressStrain |= NEEDS_STRESS;
      }
      if (needsNodalStrain()) {
         needsStressStrain |= NEEDS_STRAIN;
      }
      if (needsNodalEnergy()) {
         needsStressStrain |= NEEDS_ENERGY;
      }
      if (clearStrain) {
         needsStressStrain &= ~NEEDS_STRAIN;
      } 
      return needsStressStrain;    
   }

   public void computeStressAndStiffness (
      FemElement3d e, FemMaterial mat, ArrayList<FemMaterial> amats, 
      Matrix6d D, IncompMethod softIncomp) {

      StressScratch scratch = getSerialScratch();
      computeStressAndStiffness (e, mat, amats, D, softIncomp, scratch);
      mergeElementConditionInfo (scratch);
   }

   /**
    * Returns the scratch object used for serial stress computation, with its
    * condition information cleared.
    */
   private StressScratch getSerialScratch() {
      if (mySerialScratch == null) {
         mySerialScratch = new StressScratch (
            myPressures, myAvgDetFs, myRinv, myNodalConstraints);
      }
      mySerialScratch.clearConditionInfo();
      return mySerialScratch;
   }

   /**
    * Creates the element's material state objects if necessary. These are
    * otherwise created lazily only when state is first saved or advanced,
    * and so may not yet exist if stresses are computed before then (e.g.,
    * by {@code initialize()}). Only affects the given element, so it can be
    * called from multiple threads for different elements.
    */
   protected void ensureStateObjects (FemElement3dBase e) {
      if (e.myNumMaterialsWithState == -1) {
         e.updateStateObjects();
      }
   }

   // lock for merging element condition information from multiple threads.
   // A private lock is used, rather than synchronizing on the model, since
   // the thread that starts the parallel computation may already hold the
   // model's monitor (e.g., via a synchronized property setter), which
   // would deadlock the worker threads.
   private final Object myConditionInfoLock = new Object();

   /**
    * Merges element condition information from a scratch object into the
    * model. Can be called concurrently from multiple threads.
    */
   protected void mergeElementConditionInfo (StressScratch scratch) {
      synchronized (myConditionInfoLock) {
         if (scratch.minDetJ < myMinDetJ) {
            myMinDetJ = scratch.minDetJ;
            myMinDetJElement = scratch.minDetJElement;
         }
         myNumInverted += scratch.numInverted;
      }
   }

   /**
    * Computes the stress and stiffness for a volumetric element, using the
    * temporary storage supplied by {@code scratch}. Provided that the
    * materials are thread safe, this can be called concurrently for elements
    * that share no nodes, using a different scratch object for each thread.
    */
   protected void computeStressAndStiffness (
      FemElement3d e, FemMaterial mat, ArrayList<FemMaterial> amats, 
      Matrix6d D, IncompMethod softIncomp, StressScratch scratch) {

      ensureStateObjects (e);
      IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
      IntegrationData3d[] idata = e.getIntegrationData();
      FemNode3d[] nodes = e.getNodes();
      if (D != null) {
         D.setZero();
      }
      e.setStrainEnergy(0);

      // Only do soft incompressible computations for compressible materials
      if (!mat.isIncompressible()) {
         softIncomp = IncompMethod.OFF;
      }
      
      FemDeformedPoint dpnt = new FemDeformedPoint();
      SymmetricMatrix3d sigma = new SymmetricMatrix3d();
      Matrix3d invJ = new Matrix3d();
      
      //===========================================
      // linear material optimizations
      //===========================================

      // potentially update cached linear material
      StiffnessWarper3d warper = 
         e.getStiffnessWarper(1.0); // internally updates

      // if there is cached linear material, then apply
      if (!warper.isCacheEmpty()) {

         // compute warping rotation
         warper.computeWarpingRotation(e);

         // add force and stiffness
         for (int i = 0; i < nodes.length; i++) {
            FemNode3d ni = nodes[i];
            int bi = ni.getLocalSolveIndex();
            if (bi != -1) {
               if (D != null && !myStiffnessesValidP) {
                  for (int j = 0; j < nodes.length; j++) {
                     int bj = nodes[j].getLocalSolveIndex();
                     if (!mySolveMatrixSymmetricP || bj >= bi) {
                        warper.addNodeStiffness(e.myNbrs[i][j].getK00(), i, j);
                     }
                  }
               }
               // add node force
               warper.addNodeForce(ni.myInternalForce, i, nodes);
            }
         }
         int needsStressStrain = needsStressStrain (e, !mat.isLinear());
         if (needsStressStrain != 0) {
            accumulateLinearNodalStressStrain (
               e, amats, warper, dpnt, needsStressStrain);
         }
      }

      // exit early if no non-linear materials
      if (mat.isLinear() &&
          areLinear(amats) &&
          areLinear(e.getAugmentingMaterials()) &&
          areLinear(e.getAuxiliaryMaterials())) {
         return;
      }

      // we have some non-linear contributions
      e.setInverted(false); // will check this below

      //===========================================
      // non-linear materials
      //===========================================

      // temporary stress and tangent
      SymmetricMatrix3d sigmaTmp = new SymmetricMatrix3d();
      Matrix6d Dtmp = null;
      if (D != null) {
         Dtmp = new Matrix6d();
      }

      // incompressibility
      IncompressibleMaterialBase imat = mat.getIncompressibleComponent();

      MatrixBlock[] constraints = null;
      SymmetricMatrix3d C = new SymmetricMatrix3d();

      // initialize incompressible pressure
      double[] pbuf = scratch.pressures.getBuffer();
      double[] jbuf = scratch.avgDetFs.getBuffer();
      if (softIncomp == IncompMethod.ELEMENT) {
         computePressuresAndRinv (
            e, imat, dpnt, scratch.pressures, scratch.avgDetFs, scratch.Rinv);
         // buffers may have been reallocated
         pbuf = scratch.pressures.getBuffer();
         jbuf = scratch.avgDetFs.getBuffer();
         if (D != null) {
            constraints = e.getIncompressConstraints();
            for (int i = 0; i < e.myNodes.length; i++) {
               constraints[i].setZero();
            }
         }
      }
      int needsStressStrain = needsStressStrain (e, mat.isLinear());
      boolean needsEnergy = ((needsStressStrain & NEEDS_ENERGY) != 0);
      double[] nodalExtrapMat = null;
      if (needsStressStrain != 0) {
         nodalExtrapMat = e.getNodalAveragingMatrix().getBuffer();
      }    

      // cache invertible flag
      boolean invertible = (e.materialsAreInvertible() && areInvertible(amats));

      // loop through each integration point
      for (int k = 0; k < ipnts.length; k++) {
         IntegrationPoint3d pt = ipnts[k];
         IntegrationData3d dt = idata[k];
         MaterialStateObject state = null; // state info for materials that have state
         int ks = 0; // index to get state info from IntegrationData3d 

         dpnt.setFromIntegrationPoint (pt, dt, null, e, k);

         double detJ = invJ.fastInvert(dpnt.getJ()); // pt.computeInverseJacobian();
         scratch.checkElementCondition (e, detJ, !invertible);

         // compute shape function gradient and volume fraction
         double dv = detJ * pt.getWeight();
         // use per-thread storage, since the integration point (and its
         // internal shape gradient storage) is shared by all elements of
         // the same class
         Vector3d[] GNx = scratch.getGNx (nodes.length);
         pt.computeShapeGradient (invJ, GNx);

         // compute pressure and average detF
         double pressure = 0;
         double avgDetF = 0;
         double[] H = null;
         double K = 0; // bulk modulus, used when softIncomp == FULL

         switch (softIncomp) {
            case ELEMENT: {
               H = pt.getPressureWeights().getBuffer();
               int npvals = e.numPressureVals();
               for (int l = 0; l < npvals; l++) {
                  pressure += H[l] * pbuf[l];
                  avgDetF += H[l] * jbuf[l];
               }
               break;
            }
            case NODAL: {
               // avgDetF must track pressure: it supplies the bulk potential
               // when the strain energy density is evaluated, and a value of
               // 0 there would make that term K/2 (quadratic) or infinite
               // (logarithmic). A ratio of 1 pairs with a zero pressure.
               avgDetF = 1;
               if (e instanceof TetElement) {
                  // use the average pressure for all nodes
                  pressure = 0;
                  avgDetF = 0;
                  for (int i = 0; i < nodes.length; i++) {
                     pressure += nodes[i].myPressure;
                     avgDetF += nodalDetF (nodes[i]);
                  }
                  pressure /= nodes.length;
                  avgDetF /= nodes.length;
               }
               else if (e.integrationPointsMapToNodes()) {
                  pressure = nodes[k].myPressure;
                  avgDetF = nodalDetF (nodes[k]);
               }
               else if (e.integrationPointsInterpolateToNodes()){
                  // interpolate using shape function
                  VectorNd N = pt.getShapeWeights();
                  // XXX map to nearest node
                  int maxIdx = N.maxIndex ();
                  pressure = nodes[maxIdx].myPressure;
                  avgDetF = nodalDetF (nodes[maxIdx]);
               }
               break;
            }
            case FULL: {
               K = imat.getBulkModulus(dpnt);
               avgDetF = detJ / dt.getDetJ0();
               pressure = imat.getEffectivePressure(K, avgDetF);
               break;
            }
            default: {
               // no need to compute pressure
            }
         }

         // anisotropy rotational frame
         Matrix3d Q = (dt.myFrame != null ? dt.myFrame : Matrix3d.IDENTITY);

         dpnt.setAveragePressure(pressure);
         dpnt.setAverageDetF(avgDetF);

         // clear stress/tangents
         sigma.setZero();
         if (D != null) {
            D.setZero();
         }
         DoubleHolder sed = null; // strain energy density, if needed
         if (needsEnergy) {
            sed = new DoubleHolder();
         }

         // base material
         if (!mat.isLinear()) {
            state = (mat.hasState() ? dt.getStateObjects()[ks++] : null);
            mat.computeStressAndTangent (sigma, D, dpnt, Q, 0.0, state);
            if (needsEnergy) {
               sed.value += mat.computeStrainEnergyDensity (dpnt, Q, 0.0, state);
            }
         }


         // other materials. 
         ArrayList<FemMaterial> augmats;
         AuxiliaryMaterial[] auxmats;
         // reset pressure to zero
         dpnt.setAveragePressure(0);
         dpnt.setAverageDetF(0);
         if (amats != null) {
            ks = addStressAndTangent (sigma, D, sed, amats, dpnt, dt, ks);
         }
         if ((augmats=e.getAugmentingMaterials()) != null) {
            ks = addStressAndTangent (sigma, D, sed, augmats, dpnt, dt, ks);
         }
         if ((auxmats=e.getAuxiliaryMaterials()) != null) {
            ks = addAuxStressAndTangent (sigma, D, sed, auxmats, dpnt, pt, dt,ks);
         }

         // XXX only uses non-linear stress
         dpnt.setAveragePressure(pressure);
         if (myComputeStrainEnergy) {
            e.addStrainEnergy (dv*sed.value);
         }

         // sum stress/stiffness contributions to each node
         for (int i = 0; i < e.myNodes.length; i++) {
            FemNode3d nodei = e.myNodes[i];
            int bi = nodei.getLocalSolveIndex();

            FemUtilities.addStressForce(
               nodei.myInternalForce, GNx[i], sigma, dv);

            if (D != null) {              
               double p = 0;
               double kp = 0;
               if (softIncomp == IncompMethod.ELEMENT) {
                  FemUtilities.addToIncompressConstraints(
                     constraints[i], H, GNx[i], dv);
                  p = pressure;
               }
               else if (softIncomp == IncompMethod.FULL) {
                  double Jl = detJ / dt.getDetJ0();
                  // dJ/du_i = J GNx_i, so the dilational term is weighted by
                  // J^2 dV0, which equals J dv
                  kp = imat.getEffectiveModulus(K, Jl) * Jl * dv;
                  p = pressure;
               }

               // compute stiffness
               if (bi != -1) {
                  for (int j = 0; j < e.myNodes.length; j++) {
                     int bj = e.myNodes[j].getLocalSolveIndex();
                     if (!mySolveMatrixSymmetricP || bj >= bi) {
                        FemNodeNeighbor nbr = e.myNbrs[i][j];
                        nbr.addMaterialStiffness (GNx[i], D, GNx[j], dv);
                        nbr.addGeometricStiffness (GNx[i], sigma, GNx[j], dv);
                        if (p != 0) {
                           nbr.addPressureStiffness (GNx[i], p, GNx[j], dv);
                        }
                        if (kp != 0) {
                           nbr.addDilationalStiffness (kp, GNx[i], GNx[j]);
                        }
                     }
                  }
               }
            } // if D != null

            // nodal stress/strain
            if (nodalExtrapMat != null) {
               double a = nodalExtrapMat[i*ipnts.length + k];
               if (a != 0) {
                  accumulateNonlinearNodalStressStrain (
                     nodei, a, sigma, sed, mat, dpnt);
               }
            }
         } // looping through nodes computing stress

         // nodal incompressibility constraints
         if (D != null && softIncomp == IncompMethod.NODAL &&
             !(e instanceof TetElement)) {
            if (e.integrationPointsMapToNodes()) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(e.myNodes[k])) {
                  int j = e.getLocalNodeIndex(nbr.myNode);
                  if (j != -1) {
                     // myNodalConstraints[i].scale(dv, GNx[i]);
                     nbr.myDivBlk.scaledAdd(dv, GNx[j]);
                  }
               }
            }
            else if (e.integrationPointsInterpolateToNodes()) {
               
               // distribute according to shape function weights
               VectorNd N = pt.getShapeWeights();
               // XXX map to nearest node
               int maxIdx = N.maxIndex ();
               pressure = nodes[maxIdx].myPressure;
               for (FemNodeNeighbor nbr : getNodeNeighbors(e.myNodes[maxIdx])) {
                  int j = e.getLocalNodeIndex(nbr.myNode);
                  if (j != -1) {
                     // myNodalConstraints[i].scale(dv, GNx[i]);
                     nbr.myDivBlk.scaledAdd(dv, GNx[j]);
                  }
               }
            }
         } // soft incompressibility
      } // end looping through integration points

      if (D != null) {
         if (softIncomp == IncompMethod.NODAL && e instanceof TetElement) {
            // tet nodal incompressibility
            Vector3d[] nodalConstraints = scratch.nodalConstraints;
            ((TetElement)e).getAreaWeightedNormals(nodalConstraints);
            for (int i = 0; i < 4; i++) {
               nodalConstraints[i].scale(-1 / 12.0);
            }

            for (int i=0; i<e.numNodes(); ++i) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(e.myNodes[i])) {
                  int j = e.getLocalNodeIndex(nbr.myNode);
                  if (j != -1) {
                     nbr.myDivBlk.scaledAdd(1, nodalConstraints[j]);
                  }
               }
            }
         }
         else if (softIncomp == IncompMethod.ELEMENT) {
            // element-wise incompressibility
            for (int i = 0; i < e.myNodes.length; i++) {
               int bi = e.myNodes[i].getLocalSolveIndex();
               if (bi != -1) {
                  for (int j = 0; j < e.myNodes.length; j++) {
                     int bj = e.myNodes[j].getLocalSolveIndex();
                     if (!mySolveMatrixSymmetricP || bj >= bi) {
                        e.myNbrs[i][j].addDilationalStiffness(
                           scratch.Rinv, constraints[i], constraints[j]);
                     }
                  }
               }
            }
         }
      }
   }

   /**
    * Computes the stress and stiffness for a shell or membrane element,
    * depending on its element class, using the temporary storage supplied by
    * {@code scratch}. Provided that the materials are thread safe, this can
    * be called concurrently for elements that share no nodes, using a
    * different scratch object for each thread.
    */
   protected void computeShellElementStressAndStiffness (
      ShellElement3d e, FemMaterial mat, ArrayList<FemMaterial> amats,
      Matrix6d D, StressScratch scratch) {
      if (e.getElementClass() == ElementClass.SHELL) {
         computeShellStressAndStiffness (e, mat, amats, D, scratch);
      }
      else {
         computeMembraneStressAndStiffness (e, mat, amats, D, scratch);
      }
   }

   protected void computeShellStressAndStiffness(
      ShellElement3d e, FemMaterial mat,
      ArrayList<FemMaterial> amats, Matrix6d D) {

      StressScratch scratch = getSerialScratch();
      computeShellStressAndStiffness (e, mat, amats, D, scratch);
      mergeElementConditionInfo (scratch);
   }

   /**
    * Computes the stress and stiffness for a shell element, using the
    * temporary storage supplied by {@code scratch}.
    */
   protected void computeShellStressAndStiffness(
      ShellElement3d e, FemMaterial mat,
      ArrayList<FemMaterial> amats, Matrix6d D, StressScratch scratch) {

      ensureStateObjects (e);
      IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
      IntegrationData3d[] idata = e.getIntegrationData();
      FemNode3d[] nodes = e.getNodes();
      if (D != null) {
         D.setZero();
      }
      e.setStrainEnergy(0);

      // potentially update cached linear material

      e.setInverted(false); // will check this below
            
      StiffnessWarper3d warper = e.getStiffnessWarper(1.0); // internally updates
      FemDeformedPoint dpnt = new FemDeformedPoint();         
      // if there is cached linear material, then apply
      if (!warper.isCacheEmpty()) {

         // compute warping rotation
         warper.computeWarpingRotation(e);

         // add force and stiffness
         for (int i = 0; i < nodes.length; i++) {
            FemNode3d ni = nodes[i];
            int bi = ni.getSolveIndex();
            if (bi != -1) {
               if (D != null && !myStiffnessesValidP) {
                  for (int j = 0; j < nodes.length; j++) {
                     int bj = nodes[j].getSolveIndex();
                     if (!mySolveMatrixSymmetricP || bj >= bi) {
                        warper.addNodeStiffness(e.myNbrs[i][j], i, j);
                     }
                  }
               }
               // add node force
               warper.addNodeForce(
                  ni.myInternalForce, ni.myBackNode.myInternalForce, i, nodes);
            }
         }
         int needsStressStrain = needsStressStrain (e, !mat.isLinear());
         if (needsStressStrain != 0) {
            accumulateLinearNodalStressStrain (
               e, amats, warper, dpnt, needsStressStrain);
         }
      }

      // exit early if no non-linear materials
      if (mat.isLinear() &&
          areLinear(amats) &&
          areLinear(e.getAugmentingMaterials()) &&
          areLinear(e.getAuxiliaryMaterials())) {
         return;
      }
      
      SymmetricMatrix3d sigma = new SymmetricMatrix3d();
      Matrix3d invJ = new Matrix3d();

      // temporary stress and tangent
      SymmetricMatrix3d sigmaTmp = new SymmetricMatrix3d();
      Matrix6d Dtmp = null;
      if (D != null) {
         Dtmp = new Matrix6d();
      }
         
      int nump = e.numPlanarIntegrationPoints();
      int needsStressStrain = needsStressStrain (e, mat.isLinear());
      boolean needsEnergy = ((needsStressStrain & NEEDS_ENERGY) != 0);
      double[] nodalExtrapMat = null;
      if (needsStressStrain != 0) {
         nodalExtrapMat = e.getNodalAveragingMatrix().getBuffer();
      }
      
      boolean invertible = (e.materialsAreInvertible() && areInvertible(amats));
      
      for (int k = 0; k < ipnts.length; k++) {
         IntegrationPoint3d pt = ipnts[k];
         IntegrationData3d dt = idata[k];
         MaterialStateObject state; // state info for materials that have state
         int ks = 0; // index to get state info from IntegrationData3d 
            
         dpnt.setFromIntegrationPoint (pt, dt, null, e, k%nump);
         double detJ = invJ.fastInvert (dpnt.getJ());
         scratch.checkElementCondition (e, detJ, !invertible);

         double t = pt.getCoords().z;
         double dv = detJ * pt.getWeight();
         VectorNd Ns = pt.getShapeWeights ();
         Vector3d[] dNs = pt.getGNs();

         Matrix3d Q = (dt.getFrame() != null ? dt.getFrame() : Matrix3d.IDENTITY);

         // clear stress/tangents
         sigma.setZero();
         if (D != null) {
            D.setZero();
         }
         DoubleHolder sed = null; // strain energy density, if needed
         if (needsEnergy) {
            sed = new DoubleHolder();
         }

         // base material
         if (!mat.isLinear()) {
            state = (mat.hasState() ? dt.getStateObjects()[ks++] : null); 
            mat.computeStressAndTangent (sigma, D, dpnt, Q, 0.0, state);
            if (needsEnergy) {
               sed.value += mat.computeStrainEnergyDensity (dpnt, Q, 0.0, state);
            }
         }

         // other materials. 
         ArrayList<FemMaterial> augmats;
         AuxiliaryMaterial[] auxmats;
         // set pressure and average detF to zero
         dpnt.setAveragePressure(0);
         dpnt.setAverageDetF(0);
         if (amats != null) {
            ks = addStressAndTangent (sigma, D, sed, amats, dpnt, dt, ks);
         }
         if ((augmats=e.getAugmentingMaterials()) != null) {
            ks = addStressAndTangent (sigma, D, sed, augmats, dpnt, dt, ks);
         }
         if ((auxmats=e.getAuxiliaryMaterials()) != null) {
            ks = addAuxStressAndTangent (sigma, D, sed, auxmats, dpnt, pt, dt,ks);
         }
         if (myComputeStrainEnergy) {
            e.addStrainEnergy (dv*sed.value);
         }       

         for (int i = 0; i < e.myNodes.length; i++) {
            FemNode3d nodei = (FemNode3d) e.myNodes[i];
            int bi = nodei.getSolveIndex();
               
            // Add stress (pt.sigma) to node force
            FemUtilities.addShellStressForce(
               nodei.myInternalForce, nodei.myBackNode.myInternalForce,
               sigma, t, dv, Ns.get(i), dNs[i].x, dNs[i].y, invJ);

            if (D != null) {
               if (bi != -1) {
                  for (int j = 0; j < e.myNodes.length; j++) {
                     int bj = e.myNodes[j].getSolveIndex();
                     if (!mySolveMatrixSymmetricP || bj >= bi) {
                           
                        double iN = Ns.get(i);
                        double jN = Ns.get(j);
                           
                        Vector3d idN = dNs[i];
                        Vector3d jdN = dNs[j];
                           
                        FemNodeNeighbor nbr = e.myNbrs[i][j];
                        /* Add shell-specific material stiffness */
                        FemUtilities.addShellMaterialStiffness (
                           nbr.myK00, nbr.myK01, nbr.myK10, nbr.myK11,
                           iN, jN, idN, jdN, dv, t, invJ, 
                           /*material stress=*/sigma, 
                           /*material tangent=*/D);
                     }
                  }
               }
            }
            // nodal stress/strain
            if (nodalExtrapMat != null) {
               double a = nodalExtrapMat[i*ipnts.length + k];
               if (a != 0) {
                  accumulateNonlinearNodalStressStrain (
                     nodei, a, sigma, sed, mat, dpnt);
               }
            }
         }
      }
   }

   protected void computeMembraneStressAndStiffness(
      ShellElement3d e, FemMaterial mat,
      ArrayList<FemMaterial> amats, Matrix6d D) {

      StressScratch scratch = getSerialScratch();
      computeMembraneStressAndStiffness (e, mat, amats, D, scratch);
      mergeElementConditionInfo (scratch);
   }

   /**
    * Computes the stress and stiffness for a membrane element, using the
    * temporary storage supplied by {@code scratch}.
    */
   protected void computeMembraneStressAndStiffness(
      ShellElement3d e, FemMaterial mat,
      ArrayList<FemMaterial> amats, Matrix6d D, StressScratch scratch) {

      ensureStateObjects (e);
      IntegrationPoint3d[] ipnts = e.getIntegrationPoints();
      IntegrationData3d[] idata = e.getIntegrationData();
      FemNode3d[] nodes = e.getNodes();
      if (D != null) {
         D.setZero();
      }
      e.setStrainEnergy(0);

      // potentially update cached linear material

      e.setInverted(false); // will check this below
         
      StiffnessWarper3d warper = e.getStiffnessWarper(1.0); // internally updates
      FemDeformedPoint dpnt = new FemDeformedPoint();

      // if there is cached linear material, then apply
      if (!warper.isCacheEmpty()) {

         // compute warping rotation
         warper.computeWarpingRotation(e);

         // add force and stiffness
         for (int i = 0; i < nodes.length; i++) {
            FemNode3d ni = nodes[i];
            int bi = ni.getSolveIndex();
            if (bi != -1) {
               if (D != null && !myStiffnessesValidP) {
                  for (int j = 0; j < nodes.length; j++) {
                     int bj = nodes[j].getSolveIndex();
                     if (!mySolveMatrixSymmetricP || bj >= bi) {
                        warper.addNodeStiffness(e.myNbrs[i][j], i, j);
                     }
                  }
               }
               // add node force
               warper.addNodeForce(ni.myInternalForce, i, nodes);
            }
         }
         int needsStressStrain = needsStressStrain (e, !mat.isLinear());
         if (needsStressStrain != 0) {
            accumulateLinearNodalStressStrain (
               e, amats, warper, dpnt, needsStressStrain);
         }
      }

      // exit early if no non-linear materials
      if (mat.isLinear() &&
          areLinear(amats) &&
          areLinear(e.getAugmentingMaterials()) &&
          areLinear(e.getAuxiliaryMaterials())) {
         return;
      }
      
      SymmetricMatrix3d sigma = new SymmetricMatrix3d();
      Matrix3d invJ = new Matrix3d();

      // temporary stress and tangent
      SymmetricMatrix3d sigmaTmp = new SymmetricMatrix3d();
      Matrix6d Dtmp = null;
      if (D != null) {
         Dtmp = new Matrix6d();
      }
         
      int nump = e.numPlanarIntegrationPoints();
      int needsStressStrain = needsStressStrain (e, mat.isLinear());
      boolean needsEnergy = ((needsStressStrain & NEEDS_ENERGY) != 0);
      double[] nodalExtrapMat = null;
      if (needsStressStrain != 0) {
         nodalExtrapMat = e.getNodalAveragingMatrix().getBuffer();
      }
      
      boolean invertible = (e.materialsAreInvertible() && areInvertible(amats));

      for (int k = 0; k < nump; k++) {
         IntegrationPoint3d pt = ipnts[k];
         IntegrationData3d dt = idata[k];
         MaterialStateObject state; // state info for materials that have state
         int ks = 0; // index to get state info from IntegrationData3d 
            
         dpnt.setFromIntegrationPoint (pt, dt, null, e, k);
         double detJ = invJ.fastInvert (dpnt.getJ());
         scratch.checkElementCondition (e, detJ, !invertible);

         double dv = detJ*pt.getWeight()*e.getDefaultThickness();
         Vector3d[] dNs = pt.getGNs();

         Matrix3d Q = (dt.getFrame() != null ? dt.getFrame() : Matrix3d.IDENTITY);

         // clear stress/tangents
         sigma.setZero();
         if (D != null) {
            D.setZero();
         }
         DoubleHolder sed = null; // strain energy density, if needed
         if (needsEnergy) {
            sed = new DoubleHolder();
         }

         // base material
         if (!mat.isLinear()) {
            state = (mat.hasState() ? dt.getStateObjects()[ks++] : null); 
            mat.computeStressAndTangent (sigma, D, dpnt, Q, 0.0, state);
            if (needsEnergy) {
               sed.value += mat.computeStrainEnergyDensity (dpnt, Q, 0.0, state);
            }
         }

         // other materials. 
         ArrayList<FemMaterial> augmats;
         AuxiliaryMaterial[] auxmats;
         // set pressure and average detF to zero
         dpnt.setAveragePressure(0);
         dpnt.setAverageDetF(0);
         if (amats != null) {
            ks = addStressAndTangent (sigma, D, sed, amats, dpnt, dt, ks);
         }
         if ((augmats=e.getAugmentingMaterials()) != null) {
            ks = addStressAndTangent (sigma, D, sed, augmats, dpnt, dt, ks);
         }
         if ((auxmats=e.getAuxiliaryMaterials()) != null) {
            ks = addAuxStressAndTangent (sigma, D, sed, auxmats, dpnt, pt, dt,ks);
         }
         if (myComputeStrainEnergy) {
            e.addStrainEnergy (dv*sed.value);
         }         

         for (int i = 0; i < e.myNodes.length; i++) {
            FemNode3d nodei = (FemNode3d) e.myNodes[i];
            int bi = nodei.getSolveIndex();
               
            // Add stress (pt.sigma) to node force
            FemUtilities.addMembraneStressForce(
               nodei.myInternalForce, 
               sigma, dv, dNs[i].x, dNs[i].y, invJ);

            if (D != null) {
               if (bi != -1) {
                  for (int j = 0; j < e.myNodes.length; j++) {
                     int bj = e.myNodes[j].getSolveIndex();
                     if (!mySolveMatrixSymmetricP || bj >= bi) {
                        Vector3d idN = dNs[i];
                        Vector3d jdN = dNs[j];
                           
                        /* Add membrane-specific material stiffness */
                        FemUtilities.addMembraneMaterialStiffness (
                           e.myNbrs[i][j].myK00, idN, jdN, dv, invJ, 
                           /*material stress=*/sigma, 
                           /*material tangent=*/D);
                     }
                  }
               }
            }
            // nodal stress/strain
            if (nodalExtrapMat != null) {
               double a = nodalExtrapMat[i*ipnts.length + k];
               if (a != 0) {
                  accumulateNonlinearNodalStressStrain (
                     nodei, a, sigma, sed, mat, dpnt);
               }
            }
         }
      }
   }

   public int getJacobianType() {
      if (mySolveMatrixSymmetricP) {
         return Matrix.SYMMETRIC;
      }
      else {
         return Matrix.INDEFINITE;
      }
   }

   /**
    * Returns a list of augmenting materials which are applied to all
    * elements, or {@code null} if there are none.
    */
   public ArrayList<FemMaterial> getAugmentingMaterials() {
      if (myMaterialBundles.size() > 0) {
         ArrayList<FemMaterial> mats = new ArrayList<FemMaterial>();
         for (MaterialBundle bun : myMaterialBundles) {
            if (bun.useAllElements()) {
               mats.add (bun.getMaterial());
            }
         }
         return mats.size() > 0 ? mats: null;
      }
      else {
         return null;
      }
   }

   protected boolean checkSolveMatrixIsSymmetric() {
      if (!myMaterial.hasSymmetricTangent()) {
         return false;
      }
      ArrayList<FemMaterial> amats = getAugmentingMaterials();
      if (amats != null) {
         for (FemMaterial aug : amats) {
            if (!aug.hasSymmetricTangent()) {
               return false;
            }
         }
      }
      for (int i = 0; i < myElements.size(); i++) {
         FemElement3d e = myElements.get(i);
         FemMaterial m = e.getMaterial();
         if (m != null && !m.hasSymmetricTangent()) {
            return false;
         }
         if (e.numAugmentingMaterials() > 0) {
            for (FemMaterial aug : e.getAugmentingMaterials()) {
               if (!aug.hasSymmetricTangent()) {
                  return false;
               }
            }
         }
         if (e.numAuxiliaryMaterials() > 0) {
            for (AuxiliaryMaterial aux : e.getAuxiliaryMaterials()) {
               if (!aux.hasSymmetricTangent()) {
                  return false;
               }
            }
         }
      }
      for (int i = 0; i < myShellElements.size(); i++) {
         ShellElement3d e = myShellElements.get(i);
         FemMaterial m = e.getMaterial();
         if (m != null && !m.hasSymmetricTangent()) {
            return false;
         }
      }
      return true;
   }

   public void addSolveBlocks(SparseNumberedBlockMatrix S) {
      setNodalIncompBlocksAllocated(getSoftIncompMethod() == IncompMethod.NODAL);

      for (int i = 0; i < myNodes.size(); i++) {
         FemNode3d node = myNodes.get(i);
         node.setActiveJacobian (true);
         if (node.hasDirector()) {
            node.getBackNode().setActiveJacobian (true);
         }
         if (node.getFrameNode() != null) {
            // frame-relative: stiffness is applied to the frame node
            node.getFrameNode().setActiveJacobian (true);
         }
         for (FemNodeNeighbor nbr : getNodeNeighbors(node)) {
            nbr.addSolveBlocks (S, node);
         }
         // used for soft nodal-based incompressibilty:
         for (FemNodeNeighbor nbr : getIndirectNeighbors(node)) {
            nbr.addSolveBlocks (S, node);
         }        
      }
   }

   public void addVelJacobian(
      SparseNumberedBlockMatrix M, double s) {

      if (!myStressesValidP || !myStiffnessesValidP) {
         updateStressAndStiffness();
      }
      double sm = -s*myMassDamping;
      double sk = -s*myStiffnessDamping;
      // each neighbor adds only to its own block, so nodes can be processed
      // in parallel
      forNodeRange ((lo, hi) -> {
         for (int i = lo; i < hi; i++) {
            FemNode3d node = myNodes.get(i);
            if (node.getLocalSolveIndex() != -1) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(node)) {
                  nbr.addVelJacobian (M, node, sm, sk, myUseConsistentMass);
               }
               // used for soft nodal-based incompressibilty:
               for (FemNodeNeighbor nbr : getIndirectNeighbors(node)) {
                  nbr.addVelJacobian (M, node, sm, sk, false);
               }
            }
         }
      });
   }

   /**
    * Executes a loop body over the node index range, in parallel if
    * {@link #useParallelAssembly} is {@code true}.
    */
   protected void forNodeRange (ParallelLoop.RangeBody body) {
      int nnodes = myNodes.size();
      if (useParallelAssembly) {
         ParallelLoop.forRange (nnodes, NODE_CHUNK_SIZE, body);
      }
      else {
         body.run (0, nnodes);
      }
   }

   public void addPosJacobian(
      SparseNumberedBlockMatrix M, double s) {

      if (!myStressesValidP || !myStiffnessesValidP) {
         updateStressAndStiffness();
      }
      forNodeRange ((lo, hi) -> {
         for (int i = lo; i < hi; i++) {
            FemNode3d node = myNodes.get(i);
            if (node.getLocalSolveIndex() != -1) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(node)) {
                  nbr.addPosJacobian (M, node, -s);
               }
               // used for soft nodal-based incompressibilty:
               for (FemNodeNeighbor nbr : getIndirectNeighbors(node)) {
                  nbr.addPosJacobian (M, node, -s);
               }
            }
         }
      });
   }

   protected double checkMatrixStability(DenseMatrix D) {
      EigenDecomposition evd = new EigenDecomposition();
      evd.factorSymmetric (D, EigenDecomposition.OMIT_V);
      VectorNd eig = evd.getEigReal();
      double min = eig.get(0);
      double max = eig.get(eig.size()-1);
      if (Math.abs(max) > Math.abs(min)) {
         return min / max;
      }
      else {
         return max / min;
      }
   }

   public static boolean defaultAutoGenerateSurface = true;  // add surface mesh to model by default
   public static String DEFAULT_SURFACEMESH_NAME = "surface";
   private boolean myAutoGenerateSurface = defaultAutoGenerateSurface;
   protected boolean mySurfaceMeshValid = false;
   // private surface mesh component which is used in situations like
   // findNearestSurfaceElement() where we need a surface mesh but the
   // official surface mesh is null.
   protected FemMeshComp myInternalSurfaceMeshComp;

   public DoubleInterval getNodalPlotRangeX(SurfaceRender rendering) {

      StressStrainMeasure m = rendering.getStressStrainMeasure();
      if (m == null) {
         return null;
      }
      double min = Double.MAX_VALUE;
      double max = Double.MIN_VALUE;
      boolean useAllNodes = false;
      for (FemCutPlane cutplane : myCutPlanes) {
         if (rendering == cutplane.getSurfaceRendering()) {
            useAllNodes = true;
            break;
         }
      }
      if (useAllNodes) {
         // update values across all nodes
         for (FemNode3d node : myNodes) {
            double s = node.getStressStrainMeasure(m);
            if (s < min) {
               min = s;
            }
            if (s > max) {
               max = s;
            }
         }        
      }
      else {
         // update values across nodes associated with meshes using
         // the same ranging
         for (FemMeshComp mcomp : myMeshList) {
            if (rendering == mcomp.getSurfaceRendering()) {
               System.out.println ("  " + mcomp.getName());
               
               for (FemNode3d node : mcomp.getNodes()) {
                  double s = node.getStressStrainMeasure(m);
                  if (s < min) {
                     min = s;
                  }
                  if (s > max) {
                     max = s;
                  }             
               }
            }
         }
      }
      return new DoubleInterval(min, max);
   }
   
   public DoubleInterval getNodalPlotRange (SurfaceRender rendering) {

      StressStrainMeasure m = rendering.getStressStrainMeasure();
      if (m == null) {
         return null;
      }

      double min = Double.MAX_VALUE;
      double max = 0;
      for (int i = 0; i < myNodes.size(); i++) {
         FemNode3d node = myNodes.get(i);
         double s = (float)node.getStressStrainMeasure(m);
         if (s < min) {
            min = s;
         }
         if (s > max) {
            max = s;
         }
      }
      return new DoubleInterval(min, max);
   }

   protected void updatePlotRangeIfAuto() {
      if (mySurfaceRendering.usesStressOrStrain()) {
         if (myStressPlotRanging == Ranging.Auto) {
            myStressPlotRange.merge (getNodalPlotRange(mySurfaceRendering));
            propagateAutoStressPlotRange();
         } 
      }
   }

   /**
    * {@inheritDoc}
    */
   protected void propagateFixedStressPlotRange() {
      if (getStressPlotRanging() == Ranging.Fixed) {
         for (FemCutPlane cutplane : myCutPlanes) {
            if (cutplane.getSurfaceRendering() == mySurfaceRendering &&
                cutplane.getStressPlotRanging() == Ranging.Fixed &&
                cutplane.getStressPlotRangeMode() == PropertyMode.Inherited) {
               cutplane.setStressPlotRangeMode (PropertyMode.Inactive);
               cutplane.setStressPlotRange (getStressPlotRange());
               cutplane.setStressPlotRangeMode (PropertyMode.Inherited);
            }
         }
         for (FemMeshComp mcomp : myMeshList) {
            if (mcomp.getSurfaceRendering() == mySurfaceRendering &&
                mcomp.getStressPlotRanging() == Ranging.Fixed &&
                mcomp.getStressPlotRangeMode() == PropertyMode.Inherited) {
               mcomp.setStressPlotRangeMode (PropertyMode.Inactive);
               mcomp.setStressPlotRange (getStressPlotRange());
               mcomp.setStressPlotRangeMode (PropertyMode.Inherited);
            }
         }
      }
   }
   
   protected void propagateAutoStressPlotRange() {
      if (getStressPlotRanging() == Ranging.Auto) {
         for (FemCutPlane cutplane : myCutPlanes) {
            if (cutplane.getSurfaceRendering() == mySurfaceRendering &&
                cutplane.getStressPlotRanging() == Ranging.Auto) {
               cutplane.setStressPlotRangeMode (PropertyMode.Inactive);
               cutplane.setStressPlotRange (getStressPlotRange());
               cutplane.setStressPlotRangeMode (PropertyMode.Inherited);
            }
         }
         for (FemMeshComp mcomp : myMeshList) {
            if (mcomp.getSurfaceRendering() == mySurfaceRendering &&
                mcomp.getStressPlotRanging() == Ranging.Auto) {
               mcomp.setStressPlotRangeMode (PropertyMode.Inactive);
               mcomp.setStressPlotRange (getStressPlotRange());
               mcomp.setStressPlotRangeMode (PropertyMode.Inherited);
            }
         }       
      }
   }

   /* --- Mesh query methods --- */

   private double getVolumeError(FemElement3d e) {
      return e.getVolume() - e.getRestVolume();
   }

   private double getLocalVolumeError(
      FemNode3d[] nodes, IntegrationPoint3d pt, IntegrationData3d dt) {

      double detJ = pt.computeJacobianDeterminant(nodes);
      double vol = detJ * pt.getWeight();
      double volr = dt.getDetJ0() * pt.getWeight();
      return (vol - volr);
   }

   // integrates nodal volume error using ipnts
   private double getLocalVolumeError(
      int nidx, FemNode3d[] nodes, IntegrationPoint3d[] pt, IntegrationData3d[] dt) {

      // compute based on shape weights
      double vol = 0;
      double volr = 0;
      for (int k=0; k<pt.length; ++k) {
         double detJ = pt[k].computeJacobianDeterminant(nodes);
         VectorNd N = pt[k].getShapeWeights();

         double sw = N.get(nidx);
         vol += detJ * pt[k].getWeight()*sw;
         volr += dt[k].getDetJ0()*pt[k].getWeight()*sw;
      }
      return (vol - volr);
   }

   private boolean volumeIsControllable(FemNode3d node) {
      return node.isActiveLocal();
   }

   /**
    * Returns the volume ratio detF associated with a node for nodal
    * incompressibility, formed from the same volumes used by
    * {@link #updateNodalPressures} to set the nodal pressure. Nodes whose
    * volume is not controllable have zero pressure, and so are given a ratio
    * of 1 to keep the bulk potential consistent with that.
    */
   private double nodalDetF (FemNode3d node) {
      if (volumeIsControllable (node)) {
         return node.myVolume / node.myRestVolume;
      }
      else {
         return 1;
      }
   }

   private boolean hasControllableNodes(FemElement3d elem) {
      return elem.hasControllableNodes();
   }

   protected void updateElementCounts() {
      if (myNumTetElements == -1) {
         myNumTetElements = 0;
         myNumHexElements = 0;
         myNumNodalMappedElements = 0;
         myNumNodalInterpolatedElements = 0;
         myNumQuadraticElements = 0;
         for (int i=0; i<myElements.size(); i++) {
            FemElement3d e = myElements.get(i);
            if (e instanceof TetElement) {
               myNumTetElements++;
            }
            else if (e.integrationPointsMapToNodes()) {
               myNumNodalMappedElements++;
            } else if (e.integrationPointsInterpolateToNodes()) {
               myNumNodalInterpolatedElements++;
            }
            else if (e instanceof QuadtetElement ||
               e instanceof QuadhexElement ||
               e instanceof QuadwedgeElement ||
               e instanceof QuadpyramidElement) {
               myNumQuadraticElements++;
            }
            if (e instanceof HexElement) {
               myNumHexElements++;
            }
         }
      }
   }

   public int numTetElements() {
      updateElementCounts();
      return myNumTetElements;
   }

   public boolean hasTetMesh() {
      return numElements() == numTetElements();
   }
   
   public int numHexElements() {
      updateElementCounts();
      return myNumHexElements;
   }
   
   public boolean hasHexMesh() {
      return numElements() == numHexElements();
   }

   public int numQuadraticElements() {
      updateElementCounts();
      return myNumQuadraticElements;
   }

   protected int numNodalMappedElements() {
      updateElementCounts();
      return myNumNodalMappedElements;
   }
   
   protected int numNodalInterpolatedElements() {
      updateElementCounts();
      return myNumNodalInterpolatedElements;
   }

   private boolean hasActiveNodes() {
      for (int i = 0; i < myNodes.size(); i++) {
         if (myNodes.get(i).isActiveLocal()) {
            return true;
         }
      }
      return false;
   }
   
   /**
    * Returns a list of element-value pairs describing the aspect ratios of all
    * the tet elements in this model. Thie is sorted into descending order, so
    * that the lowest quality elements appear at the beginning.
    */
   public ArrayList<Element3dValuePair> getTetAspectRatios() {
      ArrayList<Element3dValuePair> pairs = new ArrayList<>(numTetElements());
      for (FemElement3d elem : getElements()) {
         if (elem instanceof TetElement) {
            TetElement tet = (TetElement)elem;
            pairs.add (new Element3dValuePair(tet, tet.computeAspectRatio()));
         }
      }
      // sort list into descending order
      Collections.sort (
         pairs, (a,b) -> a.value > b.value ? -1 : (a.value==b.value ? 0 : 1));
      return pairs;      
   }

   /**
    * Returns a list of element-value pairs describing the rest volumes of all
    * the volumetric elements in this model. Thie is sorted into ascending
    * order, so that the smallest elements appear at the beginning.
    */
   public ArrayList<Element3dValuePair> getElementRestVolumes() {
      ArrayList<Element3dValuePair> pairs = new ArrayList<>(numElements());
      for (FemElement3d elem : getElements()) {
         pairs.add (new Element3dValuePair(elem, elem.getRestVolume()));
      }
      // sort list into ascending order
      Collections.sort (
         pairs, (a,b) -> a.value < b.value ? -1 : (a.value==b.value ? 0 : 1));
      return pairs;      
   }

   private int numActiveNodes() {
      int num = 0;
      for (int i = 0; i < myNodes.size(); i++) {
         if (myNodes.get(i).isActiveLocal()) {
            num++;
         }
      }
      return num;
   }

   private boolean setNodalIncompBlocksAllocated(boolean allocated) {
      if (myNodalIncompBlocksAllocatedP != allocated) {
         for (FemNode3d n : myNodes) {
            if (allocated) {
               for (FemNodeNeighbor nbr_i : getNodeNeighbors(n)) {
                  FemNode3d node_i = nbr_i.myNode;
                  for (FemNodeNeighbor nbr_j : getNodeNeighbors(n)) {
                     FemNode3d node_j = nbr_j.myNode;
                     if (node_i.getNodeNeighbor(node_j) == null &&
                        node_i.getIndirectNeighbor(node_j) == null) {
                        node_i.addIndirectNeighbor(node_j);
                     }
                  }
               }
            }
            else {
               n.clearIndirectNeighbors();
            }
         }
         // XXX signal structure change for solve matrix
         myNodalIncompBlocksAllocatedP = allocated;
         return true;
      }
      else {
         return false;
      }
   }

   private void setNodalIncompConstraintsAllocated(boolean allocated) {
      if (myNodalIncompConstraintsAllocatedP != allocated) {
         for (FemNode3d n : myNodes) {
            if (allocated) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                  nbr.myDivBlk = new Matrix3x1Block();
               }
            }
            else {
               for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                  nbr.myDivBlk = null;
               }
            }
         }
         myNodalIncompConstraintsAllocatedP = allocated;
      }
   }

   private void configureHardNodalIncomp() {

      if (!hasActiveNodes()) {
         return;
      }

      // determine which nodes have which controllablity
      int ci = 0; // constraint index
      for (FemNode3d n : myNodes) {
         int idx = -1;
         // This is what we should do, but it can lead to rank-deficient
         // constraint sets:
         if (volumeIsControllable(n)) {
            idx = ci++;
         }
         n.setIncompressIndex(idx);
      }
      myNumIncompressConstraints = ci;
      myIncompressLambda.setSize(ci);
      myIncompressLambda.setZero();

      setNodalIncompConstraintsAllocated(true);
   }

   private void configureHardElementIncomp() {

      int ci = 0; // constraint index
      for (FemElement3d e : myElements) {
         int npvals = e.numPressureVals();
         int cidx = -1;
         if (hasControllableNodes(e)) {
            cidx = ci;
            ci += npvals;
         }
         e.setIncompressIndex(cidx);
         for (int i = 0; i < npvals; i++) {
            e.myLagrangePressures[i] = 0;
         }
      }
      myNumIncompressConstraints = ci;
   }


   public void clearElementConditionInfo() {
      myMinDetJ = Double.MAX_VALUE;
      myMinDetJElement = null;
      myNumInverted = 0;
   }
   
   public boolean checkElementCondition (
      FemElement3dBase e, double detJ, boolean recordInversion) {
      if (detJ < myMinDetJ) {
         myMinDetJ = detJ;
         myMinDetJElement = e;
      }
      if (detJ <= 0 && recordInversion) {
         e.setInverted(true);
         myNumInverted++;
         return false;
      }
      else {
         return true;
      }
   }

   public PointAttachment createPointAttachment (Point pnt) {
      return createPointAttachment (pnt, /*reduceTol=*/1e-8);
   }

   public PointAttachment createPointAttachment (Point pnt, double reduceTol) {

      if (pnt.isAttached()) {
         throw new IllegalArgumentException ("point is already attached");
      }
      if (ComponentUtils.isAncestorOf (this, pnt)) {
         throw new IllegalArgumentException (
            "FemModel is an ancestor of the point");
      }
      Point3d loc = new Point3d();
      FemElement3dBase elem = findNearestElement (loc, pnt.getPosition());
      FemNode3d nearestNode = null;
      double nearestDist = Double.MAX_VALUE;
      for (FemNode3d n : elem.getNodes()) {
         double d = n.distance (pnt);
         if (d < nearestDist) {
            nearestNode = n;
            nearestDist = d;
         }
      }
      if (nearestDist <= reduceTol) {
         // just attach to the node
         return new PointParticleAttachment (nearestNode, pnt);
      }
      else {
         PointAttachment pa =
            PointFem3dAttachment.create (pnt, elem, loc, reduceTol);
         return pa;
         // Coords are computed in createNearest.  the point's position will be
         // updated, if necessary, by the addRemove hook when the attachement
         // is added.
      }
   }

   /**
    * {@inheritDoc}
    */
   public FrameFem3dAttachment createFrameAttachment (
      Frame frame, RigidTransform3d TFW) {

      if (frame == null && TFW == null) {
         throw new IllegalArgumentException (
            "frame and TFW cannot both be null");
      }
      if (frame != null && frame.isAttached()) {
         throw new IllegalArgumentException ("frame is already attached");
      }
      Point3d loc = new Point3d();
      Point3d pos = new Point3d(TFW != null ? TFW.p : frame.getPose().p);
      FemElement3dBase elem = findNearestElement (loc, pos);
      if (!loc.equals (pos)) {
         TFW = new RigidTransform3d (TFW);
         TFW.p.set (loc);
      }
      FrameFem3dAttachment ffa = new FrameFem3dAttachment (frame);
      ffa.setFromElement (TFW, elem);
      if (frame != null) {
         if (DynamicAttachmentWorker.containsLoop (ffa, frame, null)) {
            throw new IllegalArgumentException (
               "attachment contains loop");
         }
      }
      return ffa;
   }

   /**
    * Returns a FrameAttachment that attaches a <code>frame</code> to this
    * component. Once attached the frame will follow the body around.  The
    * initial pose of the frame is specified by <code>TFW</code>, which gives
    * its position and orientation in world coordinates. If <code>TFW</code> is
    * <code>null</code>, then the current pose of the frame is used. If
    * <code>frame</code> is <code>null</code>, then a virtual attachment is
    * created at the initial pose specified by
    * <code>TFW</code>. <code>frame</code> and <code>TFW</code> cannot both be
    * <code>null</code>.
    * 
    * @param frame frame to be attached
    * @param TFW transform from (initial) frame coordinates to world
    * coordinates
    * @param project if true and if the frame is outside the FEM, then
    * the frame gets projected to the nearest point on the FEM
    * @return attachment attaching <code>frame</code> to this component
    */
   public FrameFem3dAttachment createFrameAttachment (
      Frame frame, RigidTransform3d TFW, boolean project) {

      if (frame == null && TFW == null) {
         throw new IllegalArgumentException (
            "frame and TFW cannot both be null");
      }
      if (frame != null && frame.isAttached()) {
         throw new IllegalArgumentException ("frame is already attached");
      }
      Point3d loc = new Point3d();
      Point3d pos = new Point3d(TFW != null ? TFW.p : frame.getPose().p);
      FemElement3dBase elem = findNearestElement (loc, pos);
      if (project && !loc.equals (pos)) {
         TFW = new RigidTransform3d (TFW);
         TFW.p.set (loc);
      }
      FrameFem3dAttachment ffa = new FrameFem3dAttachment (frame);
      ffa.setFromElement (TFW, elem);
      if (frame != null) {
         if (DynamicAttachmentWorker.containsLoop (ffa, frame, null)) {
            throw new IllegalArgumentException (
               "attachment contains loop");
         }
      }
      return ffa;
   }

   static PointFem3dAttachment getEdgeAttachment(
      FemNode3d n0, FemNode3d n1) {
      double weight = 0;
      PointFem3dAttachment attachment = null;
      LinkedList<DynamicAttachment> masters = n0.getMasterAttachments();
      if (masters == null) {
         return null;
      }
      for (DynamicAttachment a : masters) {
         if (a instanceof PointFem3dAttachment) {
            PointFem3dAttachment pfa = (PointFem3dAttachment)a;
            if (pfa.numMasters() == 2 && pfa.getSlave() instanceof FemNode3d) {
               if (containsNode(n1, pfa.getNodes())) {
                  double w = pfa.getCoordinates().get(0);
                  if (Math.abs(w - 0.5) < Math.abs(weight - 0.5)) {
                     // this point is closer
                     attachment = pfa;
                  }
               }
            }
         }
      }
      return attachment;
   }

   private FemNode3d createNode(FemNode3d[] nodes) {
      Point3d pos = new Point3d();
      FemNode3d node = new FemNode3d();
      for (FemNode3d n : nodes) {
         pos.add(n.getPosition());
      }
      pos.scale(1.0 / nodes.length);
      node.setPosition(pos);
      pos.setZero();
      for (FemNode3d n : nodes) {
         pos.add(n.getRestPosition());
      }
      pos.scale(1.0 / nodes.length);
      node.setRestPosition(pos);
      return node;
   }

   static PointFem3dAttachment getFaceAttachment(FemNode3d node) {
      if (node.getAttachment() instanceof PointFem3dAttachment) {
         PointFem3dAttachment attachment =
            (PointFem3dAttachment)node.getAttachment();
         if (attachment.numMasters() > 2) {
            return attachment;
         }
      }
      return null;
   }

   /**
    * Used only by SubdivideHex, so only concerned with volumetric elements
    */
   private int numVolumetricElementsWithFace(
      FemNode3d n0, FemNode3d n1, FemNode3d n2, FemNode3d n3) {
      HashSet<FemElement> allElems = new HashSet<FemElement>();
      LinkedList<FemElement> elemsWithFace =
         new LinkedList<FemElement>();

      allElems.addAll(n0.getElementDependencies());
      allElems.addAll(n1.getElementDependencies());
      allElems.addAll(n2.getElementDependencies());
      allElems.addAll(n3.getElementDependencies());
      for (FemElement e : allElems) {
         if (e instanceof FemElement3d &&
             ((FemElement3d)e).containsFace(n0, n1, n2, n3)) {
            elemsWithFace.add(e);
         }
      }      
      return elemsWithFace.size();
   }
   
   /**
    * Used only by SubdivideHex, so only concerned with volumetric elements
    */
   private int numVolumetricElementsWithEdge(FemNode3d n0, FemNode3d n1) {
      HashSet<FemElement> allElems = new HashSet<FemElement>();
      LinkedList<FemElement> elemsWithEdge =
         new LinkedList<FemElement>();

      allElems.addAll(n0.getElementDependencies());
      allElems.addAll(n1.getElementDependencies());
      for (FemElement e : allElems) {
         if (e instanceof FemElement3d && 
             ((FemElement3d)e).containsEdge(n0, n1)) {
            elemsWithEdge.add(e);
         }
      }     
      return elemsWithEdge.size();
   }


   private static double[] faceWeights = new double[] {0.25, 0.25, 0.25, 0.25};
   private static double[] edgeWeights = new double[] { 0.5, 0.5 };

   private PointFem3dAttachment getFaceAttachment(
      FemNode3d n0, FemNode3d n1, FemNode3d n2, FemNode3d n3) {
      VectorNd idealWeights = new VectorNd(faceWeights);
      double mindist = Double.MAX_VALUE;
      PointFem3dAttachment attachment = null;
      LinkedList<DynamicAttachment> masters = n0.getMasterAttachments();
      if (masters == null) {
         return null;
      }
      for (DynamicAttachment a : masters) {
         if (a instanceof PointFem3dAttachment) {
            PointFem3dAttachment pfa = (PointFem3dAttachment)a;
            if (pfa.numMasters() == 4 && pfa.getSlave() instanceof FemNode3d) {
               FemNode[] nodes = pfa.getNodes();
               if (containsNode(n1, nodes) &&
                  containsNode(n2, nodes) &&
                  containsNode(n3, nodes)) {
                  double d = idealWeights.distance(pfa.getCoordinates());
                  if (d < mindist) {
                     mindist = d;
                     attachment = pfa;
                  }
               }
            }
         }
      }
      return attachment;
   }

   HexElement createHex(FemNode3d[] nodes,
      int i0, int i1, int i2, int i3,
      int i4, int i5, int i6, int i7) {
      return new HexElement(nodes[i0], nodes[i1], nodes[i2], nodes[i3],
         nodes[i4], nodes[i5], nodes[i6], nodes[i7]);
   }

   public void subdivideHexs(List<HexElement> hexs) {
      for (HexElement hex : hexs) {
         subdivideHex(hex);
      }
   }

   public void subdivideHex(HexElement hex) {
      if (hex.getParent() != myElements) {
         throw new IllegalArgumentException(
            "Hex is not contained in this model");
      }
      LinkedList<FemNode3d> addedNodes = new LinkedList<FemNode3d>();
      LinkedList<FemElement3d> addedElements =
         new LinkedList<FemElement3d>();
      LinkedList<DynamicAttachmentComp> addedAttachments =
         new LinkedList<DynamicAttachmentComp>();
      LinkedList<DynamicAttachmentComp> removedAttachments =
         new LinkedList<DynamicAttachmentComp>();

      int idx = 0;
      FemNode3d[] nodes = new FemNode3d[27];
      for (FemNode3d n : hex.getNodes()) {
         nodes[idx++] = n;
      }
      for (int i = 0; i < 12; i++) {
         // for each edge ...
         FemNode3d n0 = nodes[HexElement.edgeIdxs[2 * i + 0]];
         FemNode3d n1 = nodes[HexElement.edgeIdxs[2 * i + 1]];
         PointFem3dAttachment edgeAttach = getEdgeAttachment(n0, n1);
         FemNode3d edgeNode;
         if (edgeAttach != null) {
            // use the existing mid node as the edge node
            edgeNode = (FemNode3d)edgeAttach.getSlave();
            if (numVolumetricElementsWithEdge(n0, n1) == 1) {
               // don't need the attachment any more, so remove it
               removedAttachments.add(edgeAttach);
            }
         }
         else {
            edgeNode = createNode(new FemNode3d[] { n0, n1 });
            addedNodes.add(edgeNode);
            if (numVolumetricElementsWithEdge(n0, n1) > 1) {
               PointFem3dAttachment a = new PointFem3dAttachment(edgeNode);
               a.setFromNodes (new FemNode[] { n0, n1 }, edgeWeights);
               addedAttachments.add(a);
            }
         }
         nodes[idx++] = edgeNode;
      }
      for (int i = 0; i < 6; i++) {
         // for each face ...
         FemNode3d n0 = nodes[HexElement.faceIdxs[4 * i + 0]];
         FemNode3d n1 = nodes[HexElement.faceIdxs[4 * i + 1]];
         FemNode3d n2 = nodes[HexElement.faceIdxs[4 * i + 2]];
         FemNode3d n3 = nodes[HexElement.faceIdxs[4 * i + 3]];
         PointFem3dAttachment faceAttach = getFaceAttachment(n0, n1, n2, n3);
         FemNode3d faceNode;
         if (faceAttach != null) {
            // use the existing center node as the face node
            faceNode = (FemNode3d)faceAttach.getSlave();
            if (numVolumetricElementsWithFace(n0, n1, n2, n3) == 1) {
               // don't need the attachment any more, so remove it
               removedAttachments.add(faceAttach);
            }
         }
         else {
            faceNode = createNode(new FemNode3d[] { n0, n1, n2, n3 });
            addedNodes.add(faceNode);
            if (numVolumetricElementsWithFace(n0, n1, n2, n3) > 1) {
               PointFem3dAttachment a = new PointFem3dAttachment(faceNode);
               a.setFromNodes (new FemNode[] { n0, n1, n2, n3 }, faceWeights);
               addedAttachments.add(a);
            }
         }
         nodes[idx++] = faceNode;
      }

      FemNode3d centerNode = createNode((FemNode3d[])hex.getNodes());
      addedNodes.add(centerNode);
      nodes[idx++] = centerNode;

      addedElements.add(createHex(nodes, 0, 8, 20, 11, 16, 24, 26, 23));
      addedElements.add(createHex(nodes, 8, 1, 9, 20, 24, 17, 21, 26));
      addedElements.add(createHex(nodes, 20, 9, 2, 10, 26, 21, 18, 25));
      addedElements.add(createHex(nodes, 11, 20, 10, 3, 23, 26, 25, 19));
      addedElements.add(createHex(nodes, 16, 24, 26, 23, 4, 12, 22, 15));
      addedElements.add(createHex(nodes, 24, 17, 21, 26, 12,

         5, 13, 22));
      addedElements.add(createHex(nodes, 26, 21, 18, 25, 22, 13, 6, 14));
      addedElements.add(createHex(nodes, 23, 26, 25, 19, 15, 22, 14, 7));

      for (DynamicAttachmentComp a : removedAttachments) {
         removeAttachment(a);
      }
      removeElement(hex);
      for (FemNode3d n : addedNodes) {
         addNode(n);
      }
      for (FemElement3d e : addedElements) {
         addElement(e);
      }
      for (DynamicAttachmentComp a : addedAttachments) {
         addAttachment(a);
      }
   }

   /* --- Constrainer Methods --- */

   public double updateConstraints(double t, int flags) {
      double maxpen = -1;
      if (usingAttachedRelativeFrame()) {
         myFrameConstraint.updateConstraints (t, flags);
         maxpen = 0;
      }
      updateVolume();
      if (getHardIncompMethod() != IncompMethod.OFF) {
         updateHardIncompInfo(t);
         maxpen = 0;
      }
      return maxpen;
   }

   public void getConstrainedComponents (HashSet<DynamicComponent> comps) {
      if (getHardIncompMethod() != IncompMethod.OFF) {
         comps.addAll (myNodes);
      }
   }

   public int setIncompForces (double[] lbuf, double s, int idx) {
      IncompMethod hardIncomp = getHardIncompMethod();
      if (hardIncomp == IncompMethod.NODAL) {
         double[] ibuf = myIncompressLambda.getBuffer();
         for (int i=0; i<myNumIncompressConstraints; i++) {
            ibuf[i] = lbuf[idx++]*s;
         }
      }
      else if (hardIncomp == IncompMethod.ELEMENT) {
         for (int i = 0; i < myElements.size(); i++) {
            FemElement3d e = myElements.get(i);
            if (e.getIncompressIndex() != -1) {
               for (int k = 0; k < e.numPressureVals(); k++) {
                  e.myLagrangePressures[k] = lbuf[idx++]*s;
               }
            }
         }
      }
      return idx;
   }

   public int setBilateralForces(VectorNd lam, double s, int idx) {

      if (usingAttachedRelativeFrame()) {
         idx = myFrameConstraint.setBilateralForces (lam, s, idx);
      }
      return setIncompForces (lam.getBuffer(), s, idx);
   }

   public void zeroForces() {

      if (usingAttachedRelativeFrame()) {
         myFrameConstraint.zeroForces();
      }
      IncompMethod hardIncomp = getHardIncompMethod();
      if (hardIncomp == IncompMethod.NODAL) {
         myIncompressLambda.setZero();
      }
      else if (hardIncomp == IncompMethod.ELEMENT) {
         for (int i = 0; i < myElements.size(); i++) {
            FemElement3d e = myElements.get(i);
            if (e.getIncompressIndex() != -1) {
               for (int k = 0; k < e.numPressureVals(); k++) {
                  e.myLagrangePressures[k] = 0;
               }
            }
         }
      }
   }

   public int getIncompForces (double[] lbuf, int idx) {
      IncompMethod hardIncomp = getHardIncompMethod();
      if (hardIncomp == IncompMethod.NODAL) { 
         double[] ibuf = myIncompressLambda.getBuffer();
         for (int i=0; i<myNumIncompressConstraints; i++) {
            lbuf[idx++] = ibuf[i];
         }
      }
      else if (hardIncomp == IncompMethod.ELEMENT) {
         for (int i = 0; i < myElements.size(); i++) {
            FemElement3d e = myElements.get(i);
            if (e.getIncompressIndex() != -1) {
               for (int k = 0; k < e.numPressureVals(); k++) {
                  lbuf[idx++] = e.myLagrangePressures[k];
               }
            }
         }
      }
      return idx;
   }

   public int getBilateralForces(VectorNd lam, int idx) {

      if (usingAttachedRelativeFrame()) {
         idx = myFrameConstraint.getBilateralForces (lam, idx);
      }
      return getIncompForces (lam.getBuffer(), idx);
   }

   public void getBilateralSizes (VectorNi sizes) {

      if (usingAttachedRelativeFrame()) {
         myFrameConstraint.getBilateralSizes (sizes);
      }
      IncompMethod hardIncomp = getHardIncompMethod();
      if (hardIncomp != IncompMethod.OFF) {
         if (!myHardIncompConfigValidP) {
            configureHardIncomp();
         }
         if (hardIncomp == IncompMethod.NODAL) {
            for (int i = 0; i < myNumIncompressConstraints; i++) {
               sizes.append(1);
            }
         }
         else if (hardIncomp == IncompMethod.ELEMENT) {
            for (int i = 0; i < myElements.size(); i++) {
               FemElement3d e = myElements.get(i);
               if (e.getIncompressIndex() != -1) {
                  sizes.append(e.numPressureVals());
               }
            }
         }
      }
   }

   public int addBilateralConstraints(
      SparseBlockMatrix GT, VectorNd dg, int numb) {

      if (usingAttachedRelativeFrame()) {
         numb = myFrameConstraint.addBilateralConstraints (GT, dg, numb);
      }
      IncompMethod hardIncomp = getHardIncompMethod();
      if (hardIncomp != IncompMethod.OFF) {

         // add the necessary columns to the matrix
         int ncons = myNumIncompressConstraints;

         int bj = GT.numBlockCols();
         if (hardIncomp == IncompMethod.NODAL) {
            // for TET case, ncons equals number of constraint blocks
            for (int j = 0; j < ncons; j++) {
               GT.addCol(1);
            }
            // For controllable node, add the incompressibility constraint
            boolean printed = false;
            for (FemNode3d n : myNodes) {
               if (n.getIncompressIndex() != -1) {
                  for (FemNodeNeighbor nbr : getNodeNeighbors(n)) {
                     GT.addBlock(
                        nbr.myNode.getLocalSolveIndex(), bj, nbr.myDivBlk);
                  }
                  bj++;
               }
            }
         }
         else if (hardIncomp == IncompMethod.ELEMENT) {
            for (FemElement3d e : myElements) {
               if (e.getIncompressIndex() != -1) {
                  MatrixBlock[] constraints;
                  constraints = e.getIncompressConstraints();
                  for (int i = 0; i < e.numNodes(); i++) {
                     FemNode3d n = e.myNodes[i];
                     GT.addBlock(n.getLocalSolveIndex(), bj, constraints[i]);
                  }
                  bj++;
               }
            }
         }
         if (dg != null) {
            double[] dbuf = dg.getBuffer();
            for (int i = 0; i < ncons; i++) {
               dbuf[numb + i] = myDg.get(i);
            }
         }
         numb += ncons;
      }
      return numb;
   }

   public static boolean debugx = false;

   public int getBilateralInfo(
      ConstraintInfo[] ginfo, int idx) {

      if (usingAttachedRelativeFrame()) {
         idx = myFrameConstraint.getBilateralInfo (ginfo, idx);
      }
      IncompMethod hardIncomp = getHardIncompMethod();
      if (hardIncomp != IncompMethod.OFF) {
         int ncols = myNumIncompressConstraints;
         int ci;

         double damping = 0;
         if (myIncompCompliance != 0) {
            // set critical damping
            double mass = getMass() / myNumIncompressConstraints;
            damping = 2 * Math.sqrt(mass / myIncompCompliance);
         }

         updateVolume();
         if (hardIncomp == IncompMethod.NODAL) {
            for (ci = 0; ci < ncols; ci++) {
               ConstraintInfo gi = ginfo[idx + ci];
               gi.dist = 0; // values will be accumulated below
               gi.compliance = myIncompCompliance;
               gi.damping = damping;
               gi.stepDamping = 0;
               gi.force = 0;
            }

            for (FemElement3d elem : myElements) {
               if (elem instanceof TetElement) {
                  double tdiv = getVolumeError(elem);
                  for (int j = 0; j < 4; j++) {
                     FemNode3d node = elem.myNodes[j];
                     if ((ci = node.getIncompressIndex()) != -1) {
                        // if the tet contains inactive nodes, should
                        // we use something other than 0.25*tdiv?
                        ginfo[idx + ci].dist += tdiv * 0.25;
                     }
                  }
               }
               else if (elem.integrationPointsMapToNodes()) {
                  FemNode3d[] nodes = elem.myNodes;
                  IntegrationPoint3d[] ipnts = elem.getIntegrationPoints();
                  IntegrationData3d[] idata = elem.getIntegrationData();
                  double verr;
                  for (int i = 0; i < nodes.length; i++) {
                     if ((ci = nodes[i].getIncompressIndex()) != -1) {
                        verr = getLocalVolumeError(nodes, ipnts[i], idata[i]);
                        ginfo[idx + ci].dist += verr;
                     }
                  }
               } else {
                  // computes constraint distance using shape functions
                  FemNode3d[] nodes = elem.myNodes;
                  IntegrationPoint3d[] ipnts = elem.getIntegrationPoints();
                  IntegrationData3d[] idata = elem.getIntegrationData();
                  double verr;
                  for (int i = 0; i < nodes.length; i++) {
                     if ((ci = nodes[i].getIncompressIndex()) != -1) {
                        verr = getLocalVolumeError(i, nodes, ipnts, idata);
                        ginfo[idx + ci].dist += verr;
                     }
                  } 
               }
            }
         }
         else if (hardIncomp == IncompMethod.ELEMENT) {
            ci = idx;
            for (FemElement3d e : myElements) {
               e.getRestVolume(); // makes sure rest volume is updated
               if (e.getIncompressIndex() != -1) {
                  for (int k = 0; k < e.numPressureVals(); k++) {
                     ConstraintInfo gi = ginfo[ci++];
                     gi.dist = e.myVolumes[k] - e.myRestVolumes[k];
                     gi.compliance = myIncompCompliance;
                     gi.damping = damping;
                     gi.stepDamping = 0;
                     gi.force = 0;
                  }
               }
            }
         }
         idx += ncols;
      }
      return idx;
   }

   /* --- Aux State Methods --- */
   
   public void getAuxStateComponents(List<HasNumericState> comps, int level) {
      comps.add(this);
      for (FemElement3dBase e : getAllElements()) {
         if (e.hasState()) {
            comps.add (e);
         }
      }
   }

   public void getState(DataBuffer data) {
      super.getState (data);
      if (usingAttachedRelativeFrame()) {
         myFrameConstraint.getState (data);
      }
   }
   
   public void setState(DataBuffer data) {
      super.setState (data);
      if (usingAttachedRelativeFrame()) {
         myFrameConstraint.setState (data);
      }
   }

   /* --- Render Methods --- */
   
   public void getSelection(LinkedList<Object> list, int qid) {
      super.getSelection(list, qid);
   }

   public void prerender(RenderList list) {
      list.addIfVisible(myFrame);
      list.addIfVisible(myNodes);
      list.addIfVisible(myElements);
      list.addIfVisible(myShellElements);
      list.addIfVisible(myMarkers);
      list.addIfVisible(myAttachedFrames);

      // build surface mesh if needed
      if (myAutoGenerateSurface && !mySurfaceMeshValid) {
         getSurfaceMesh();  // triggers creation of surface mesh
      }
      updatePlotRangeIfAuto();
      // must add meshList *after* mesh and plot ranges have been updated
      list.addIfVisible(myMeshList);
      list.addIfVisible(myCutPlanes);
      for (FieldComponent f : myFieldList) {
         if (f instanceof Renderable) {
            list.addIfVisible((Renderable)f);
         }
      }

      myAuxiliaryMaterialList.prerender(list);
      myMaterialBundles.prerender(list);
   }

   public void render(Renderer renderer, int flags) {
      if (myDirectorRenderLen > 0) {
         float s = (float)myDirectorRenderLen;
         renderer.beginDraw (DrawMode.LINES);
         renderer.setLineWidth (myRenderProps.getLineWidth());
         renderer.setColor (myRenderProps.getLineColor());
         for (FemNode3d n : myNodes) {
            if (n.hasDirector()) {
               // let x and y be the positions of the front and back nodes.
               // then draw a line from x to (1+s)x+y
               float[] x = n.myRenderCoords;
               float[] y = n.myBackNode.myRenderCoords;
               renderer.addVertex (
                  x[0], x[1], x[2]);
               renderer.addVertex (
                  (1+s)*x[0]-s*y[0], (1+s)*x[1]-s*y[1], (1+s)*x[2]-s*y[2]);
            }
         }
         renderer.endDraw ();
      }
   }

   @Override   
   public void applyForces (double t) {
      super.applyForces (t);
      if (myFrameRelativeP) {
         myFrame.applyForces (t);
      }
   }

   @Override
   public void updateBounds(Vector3d pmin, Vector3d pmax) {
      updateSlavePos();
      super.updateBounds(pmin, pmax);

      myMeshList.updateBounds(pmin, pmax);
      myCutPlanes.updateBounds(pmin, pmax);
   }

   /* --- I/O and Copy Methods --- */
   
   // XXX hack. Provide a reference to the FEM currently being scanned
   // so subcomponents can access references to the FEM without having
   // to go through postscan().
   static FemModel myScanningFem;
   
   static FemModel getScanningFem() {
      return myScanningFem;
   }
   
   public void scan(ReaderTokenizer rtok, Object ref) throws IOException {
      doclear();
      setDefaultValues();
      myScanningFem = this;
      super.scan(rtok, ref);
      myScanningFem = null;
      invalidateStressAndStiffness();
      notifyStructureChanged(this);
   }

   protected boolean scanItem (ReaderTokenizer rtok, Deque<ScanToken> tokens)
      throws IOException {

      rtok.nextToken();
      if (scanAttributeName (rtok, "minBound")) {
         myMinBound = new Point3d();
         myMinBound.scan(rtok);
         return true;
      }
      else if (scanAttributeName (rtok, "maxBound")) {
         myMaxBound = new Point3d();
         myMaxBound.scan(rtok);
         return true;
      }
      else if (scanAttributeName (rtok, "autoGenerateSurface")) {
         myAutoGenerateSurface = rtok.scanBoolean();
         return true;
      }
      else if (scanAttributeName (rtok, "surfaceMeshValid")) {
         // need to defer setting surfaceMeshValid to the end of postscan
         // since otherwise it will be cleared as the FEM is built
         boolean surfaceMeshValid = rtok.scanBoolean();
         tokens.offer (new StringToken ("surfaceMeshValid", rtok.lineno()));
         tokens.offer (new IntegerToken (surfaceMeshValid ? 1 : 0));
         return true;
      }

      rtok.pushBack();
      return super.scanItem (rtok, tokens);
   }

   protected boolean postscanItem (
      Deque<ScanToken> tokens, CompositeComponent ancestor) throws IOException {

      if (postscanAttributeName (tokens, "surfaceMeshValid")) {
         IntegerToken tok = (IntegerToken)tokens.poll();
         mySurfaceMeshValid = (tok.value() == 0 ? false : true);
         return true;
      }
      return super.postscanItem (tokens, ancestor);
   } 

   public void postscan (
      Deque<ScanToken> tokens, CompositeComponent ancestor) throws IOException {
      super.postscan (tokens, ancestor);
      invalidateStressAndStiffness();
      notifyStructureChanged(this);
   }

   public boolean writeSurfaceMesh(PrintWriter pw) {
      FemMeshComp fm = getSurfaceMeshComp();
      if (fm != null) {
         return fm.writeMesh (pw);
      }
      else {
         return false;
      }
   }

   public void writeSurfaceMesh(String fileName) {
      IndentingPrintWriter pw = null;
      try {
         pw = ArtisynthIO.newIndentingPrintWriter(fileName);
         writeSurfaceMesh (pw);
      } catch (IOException e) {
         e.printStackTrace();
      }
      finally {
         if (pw != null) {
            pw.close();
         }
      }
   }

   public FemMeshComp scanSurfaceMesh(ReaderTokenizer rtok) throws IOException {
      // Create embedded mesh
      FemMeshComp surfMesh = doGetSurfaceMeshComp();
      surfMesh.scanMesh (rtok);
      myAutoGenerateSurface = false;
      mySurfaceMeshValid = true;
      System.out.println ("surfaceMeshValid");
      myInternalSurfaceMeshComp = null;
      return surfMesh;
   }

   public FemMeshComp scanSurfaceMesh(String fileName) throws IOException {
      return scanSurfaceMesh(ArtisynthIO.newReaderTokenizer(fileName));
   }

   public FemMeshComp scanMesh (ReaderTokenizer rtok) throws IOException {
      FemMeshComp mesh = new FemMeshComp (this);
      mesh.scanMesh (rtok);
      return mesh;
   }

   public FemMeshComp scanMesh (String fileName) throws IOException {
      return scanMesh (ArtisynthIO.newReaderTokenizer(fileName));
   }

   protected void writeItems (
      PrintWriter pw, NumberFormat fmt, CompositeComponent ancestor)
         throws IOException {
      if (myMinBound != null) {
         pw.println("minBound=[" + myMinBound.toString(fmt) + "]");
      }
      if (myMaxBound != null) {
         pw.println("maxBound=[" + myMaxBound.toString(fmt) + "]");
      }
      pw.println("autoGenerateSurface=" + myAutoGenerateSurface);

      super.writeItems(pw, fmt, ancestor);
      // need to write out surfaceMeshValid at the end because otherwise
      // it will be set invalid as the FEM is being built 
      pw.println("surfaceMeshValid=" + mySurfaceMeshValid);
   }

   /**
    * {@inheritDoc}
    */
   public boolean isDuplicatable() {
      return true;
   }

   public boolean getCopyReferences(
      List<ModelComponent> refs, ModelComponent ancestor) {

      return true;
   }

   @Override
   public FemModel3d copy (
      int flags, Map<ModelComponent,ModelComponent> copyMap) {

      if (copyMap == null) {
         copyMap = new HashMap<ModelComponent,ModelComponent>();
         flags |= CopyableComponent.COPY_REFERENCES;
      }

      FemModel3d fem = (FemModel3d)super.copy(flags, copyMap);
      copyMap.put (this, fem);

      // fem.myFrame was created in super.copy(), but we redo this
      // so as to create an exact copy of the orginal frame
      FemModelFrame newFrame = myFrame.copy (flags, copyMap);
      newFrame.setName (myFrame.getName());
      copyMap.put(myFrame, newFrame);
      fem.myFrame = newFrame;
      if (myFrameConstraint != null) {
         fem.attachFrame (myFrame.getPose());
      }
      else {
         fem.attachFrame (null);
      }
      fem.myFrameRelativeP = myFrameRelativeP;
      fem.setFrameAttached (myFrameRelativeP);

      for (FemNode3d n : myNodes) {
         FemNode3d newn = n.copy(flags, copyMap);
         newn.setName(n.getName());
         copyMap.put(n, newn);
         fem.myNodes.addNumbered(newn, n.getNumber());
         fem.myNodes.setRenderProps(myNodes.getRenderProps());
      }
      for (FemElement3d e : myElements) {
         FemElement3d newe = e.copy(flags, copyMap);
         newe.setName(e.getName());
         copyMap.put(e, newe);
         fem.myElements.addNumbered(newe, e.getNumber());
         fem.myElements.setRenderProps(myElements.getRenderProps());
      }
      for (ShellElement3d e : myShellElements) {
         ShellElement3d newe = e.copy(flags, copyMap);
         newe.setName(e.getName());
         copyMap.put(e, newe);
         fem.myShellElements.addNumbered(newe, e.getNumber());
         fem.myShellElements.setRenderProps(myShellElements.getRenderProps());
      }
      for (FemMarker m : myMarkers) {
         FemMarker newm = m.copy(flags, copyMap);
         newm.setName(m.getName());
         fem.myMarkers.addNumbered(newm, m.getNumber());
         fem.myMarkers.setRenderProps(myMarkers.getRenderProps());
      }
      for (FemAttachedFrame f : myAttachedFrames) {
         FemAttachedFrame newf = f.copy(flags, copyMap);
         newf.setName(f.getName());
         fem.myAttachedFrames.addNumbered(newf, f.getNumber());
         fem.myAttachedFrames.setRenderProps(myAttachedFrames.getRenderProps());
      }
      for (DynamicAttachmentComp a : myAttachments) {
         DynamicAttachmentComp newa = a.copy(flags, copyMap);
         newa.setName(a.getName());
         fem.myAttachments.addNumbered(newa, a.getNumber());
      }

      fem.ansysElemProps = new HashMap<FemElement3d,int[]>();
      for (Map.Entry<FemElement3d,int[]> ent : ansysElemProps.entrySet()) {
         FemElement3d newe = (FemElement3d)copyMap.get(ent.getKey());
         int[] props = ArraySupport.copy(ent.getValue());
         fem.ansysElemProps.put(newe, props);
      }
      for (int i=0; i<myMeshList.size(); i++) {
         FemMeshComp mc = myMeshList.get(i);
         FemMeshComp newFmc = mc.copy(flags, copyMap);
         newFmc.setName (mc.getName());
         if (i == 0) {
            fem.myMeshList.addFixed (newFmc);
         }
         else {
            fem.addMeshComp(newFmc);
         }
         // do this this since addMesh sets collidability by default
         newFmc.setCollidable (mc.getCollidable());        
      }
      for (int i=0; i<myCutPlanes.size(); i++) {
         FemCutPlane cp = myCutPlanes.get(i);
         FemCutPlane newcp = cp.copy(flags, copyMap);
         newcp.setName (cp.getName());
         fem.addCutPlane(newcp);
      }

      fem.myAutoGenerateSurface = myAutoGenerateSurface;
      fem.mySurfaceMeshValid = mySurfaceMeshValid;
      fem.myInternalSurfaceMeshComp = null;

      fem.setElementWidgetSizeMode(myElementWidgetSizeMode);
      if (myElementWidgetSizeMode == PropertyMode.Explicit) {
         fem.setElementWidgetSize(myElementWidgetSize);
      }

      fem.clearCachedData(null);

      fem.myAABBTree = null;
      fem.myBVTreeValid = false;

      fem.myNumIncompressConstraints = 0;
      fem.myHardIncompUpdateTime = -1;

      fem.updateStressStrainRenderFlags();

      fem.myHardIncompMethod = myHardIncompMethod;
      fem.myHardIncompMethodValidP = myHardIncompMethodValidP;
      fem.mySoftIncompMethod = mySoftIncompMethod;
      fem.mySoftIncompMethodValidP = mySoftIncompMethodValidP;

      fem.myNodalIncompBlocksAllocatedP = false;
      fem.myNodalIncompConstraintsAllocatedP = false;

      fem.myPressures = new VectorNd(MAX_PRESSURE_VALS);
      fem.myKp = new double[MAX_PRESSURE_VALS];
      fem.myNodalConstraints = new Vector3d[MAX_NODAL_INCOMP_NODES];
      for (int i = 0; i < MAX_NODAL_INCOMP_NODES; i++) {
         fem.myNodalConstraints[i] = new Vector3d();
      }
      if ((flags & CopyableComponent.REST_POSITION) != 0) {
         fem.updateSlavePos();
      }
      return fem;
   }

   /* --- ANSYS Support Methods --- */

   /**
    * Prints the nodes of this FEM in a format which is compatible with ANSYS.
    * 
    * @param pw
    * PrintWriter to which nodes are written
    */
   public void printANSYSNodes(PrintWriter pw) {
      NumberFormat ifmt = new NumberFormat("%8d");
      int nodeIdx = 1;
      for (FemNode3d n : myNodes) {
         pw.println(ifmt.format(nodeIdx) + " "
            + n.myRest.toString("%16.9e    "));
         nodeIdx++;
      }
      pw.flush();
   }

   /**
    * Prints the elements of this FEM in a format which is compatible with
    * ANSYS.
    * 
    * @param pw
    * PrintWriter to which elements are written
    */
   public void printANSYSElements(PrintWriter pw) {
      NumberFormat dfmt = new NumberFormat("%6d");
      int femIdx = 1;
      for (FemElement3d e : myElements) {
         FemNode3d[] nodes = e.getNodes();
         int[] nums = new int[13];
         if (e instanceof TetElement) {
            int idx0 = myNodes.indexOf(nodes[0]) + 1;
            int idx1 = myNodes.indexOf(nodes[1]) + 1;
            int idx2 = myNodes.indexOf(nodes[2]) + 1;
            int idx3 = myNodes.indexOf(nodes[3]) + 1;

            nums[0] = idx0;
            nums[1] = idx1;
            nums[2] = idx2;
            nums[3] = idx2;
            nums[4] = idx3;
            nums[5] = idx3;
            nums[6] = idx3;
            nums[7] = idx3;
         }
         else {
            throw new IllegalArgumentException("Unknown element type: "
               + e.getClass().getName());
         }
         for (int i = 8; i < 12; i++) {
            nums[i] = 1;
         }
         nums[12] = 0;
         for (int i = 0; i < nums.length; i++) {
            pw.print(dfmt.format(nums[i]));
         }
         pw.println("       " + femIdx);
         femIdx++;

      }
      pw.flush();
   }

   /**
    * Sets the numbering for the nodes, elements and shell elements in this FEM
    * to be one-based (as opposed to the default numbering, which is
    * zero-based). Numbering for other component lists is unchanged.  This
    * method is intended to help make the node and element numbering compatible
    * with FEM systems, such as Abaqus and ANSYS, that use one-based numbering.
    * 
    * <p> This method is mainly intended to be used for testing and debugging.
    * When one-based numbering is enabled, the numbers of any existing nodes
    * and elements are incremented by one. Likewise, when numbering is
    * disabled, the numbers of existing nodes and elements are decremented
    * incremented by one. To avoid number-related inconsistencies with other
    * components, such as fields, is it recommended that this method be called
    * when the FEM is first created, and before it is used within an Ansys or
    * Abaqus reader.
    *
    * @param oneBased enables (or diables) one-based numbering for this FEM
    */
   public void setOneBasedNodeElementNumbering (boolean oneBased) {
     myNodes.setOneBasedNumbering (oneBased);
     myElements.setOneBasedNumbering (oneBased);     
     myShellElements.setOneBasedNumbering (oneBased);     
   }

   /**
    * Queries whether the numbering for the nodes, elements and shell elements
    * in this FEM is one-based. See {@link #setOneBasedNodeElementNumbering}
    * for details.
    *
    * @return {@code true} if node and element numbering is one-based.
    */
   public boolean getOneBasedNodeElementNumbering () {
      return (myNodes.getOneBasedNumbering() &&
              myElements.getOneBasedNumbering() &&
              myShellElements.getOneBasedNumbering());
   }

   /* --- Frame Support Methods --- */

   public FemModelFrame getFrame() {
      return myFrame;
   }

   public boolean usingAttachedRelativeFrame() {
      return myFrameConstraint != null && myFrameRelativeP;
   }

   public FrameFem3dConstraint getFrameConstraint() {
      return myFrameConstraint;
   }

   public void attachFrame (RigidTransform3d TRW) {
      if (TRW == null) {
         myFrameConstraint = null;
         myFrame.setPose (RigidTransform3d.IDENTITY);
         myFrame.setVelocity (Twist.ZERO);
      }
      else {
         if (numAllElements() == 0) {
            throw new IllegalStateException (
               "Can't attach frame to a FEM with no elements");
         }
         if (attachFrameToAllNodes) {
            VectorNd weights = new VectorNd (numNodes());
            // weights nodes by normalized mass
            int i = 0;
            for (FemNode3d n : getNodes()) {
               weights.set (i++, n.getMass());
            }
            weights.scale (1/weights.sum());
            myFrame.setPose (TRW); // only rotational part will be kept
            myFrameConstraint =
               new FrameFem3dConstraint (myFrame, getNodes(), weights);
         }
         else {
            RigidTransform3d TX = new RigidTransform3d(TRW);
            Point3d pos = new Point3d(TRW.p);
            Point3d newLoc = new Point3d();
            FemElement3dBase elem = findNearestElement (newLoc, pos);
            TX.p.set (newLoc);
            
            myFrame.setPose (TX);
            myFrameConstraint = new FrameFem3dConstraint (myFrame, elem);
         }
      }
   }

   public void getDynamicComponents (
      List<DynamicComponent> active,
      List<DynamicComponent> attached, 
      List<DynamicComponent> parametric) {

      for (int i=0; i<numNodes(); i++) {
         FemNode3d n = getNodes().get(i);
         MechSystemBase.placeDynamicComponent (
            active, attached, parametric, n);
         if (n.hasDirector()) {
            MechSystemBase.placeDynamicComponent (
               active, attached, parametric, n.myBackNode);
         }
      }
      for (int i=0; i<myMarkers.size(); i++) {
         attached.add (myMarkers.get(i));
      }
      for (int i=0; i<myAttachedFrames.size(); i++) {
         attached.add (myAttachedFrames.get(i));
      }

      if (myFrameRelativeP) {
         // XXX not yet supported for shell models
         if (myFrame.isActive()) {
            active.add (myFrame);
         }
         else {
            parametric.add (myFrame);
         }
         for (int i=0; i<numNodes(); i++) {
            MechSystemBase.placeDynamicComponent (
               active, attached, parametric, getNode(i).myFrameNode);
         }
      }
      else {
         attached.add (myFrame);
      }
   }
   
   protected void recursivelyGetDynamicComps (
      CompositeComponent comp, List<DynamicComponent> list) {
      for (int i=0; i<comp.numComponents(); i++) {
         ModelComponent c = comp.get (i);
         if (c instanceof DynamicComponent) {
            list.add ((DynamicComponent)c);
         }
         if (c instanceof CompositeComponent) {
            recursivelyGetDynamicComps ((CompositeComponent)c, list);
         }
      }
   }

   public void getDynamicComponents (List<DynamicComponent> comps) {
      for (FemNode3d n : getNodes()) {
         comps.add (n);
         if (n.hasDirector()) {
            comps.add (n.myBackNode);
         }
      }
      comps.addAll (myMarkers);
      recursivelyGetDynamicComps (myAttachedFrames, comps);
      comps.add (myFrame);
      if (myFrameRelativeP) {
         // XXX not yet supported for shell models
         for (FemNode3d n : getNodes()) {
            comps.add (n.myFrameNode);
         }
      }
    }

   public void addGeneralMassBlocks (SparseNumberedBlockMatrix M) {
      if (myFrameRelativeP && useFrameRelativeCouplingMasses) {
         int bi = myFrame.getSolveIndex();
         if (bi != -1) {
            for (int i=0; i<myNodes.size(); i++) {
               int bj = myNodes.get(i).getLocalSolveIndex();
               if (bj != -1) {
                  M.addBlock (bi, bj, new Matrix6x3Block());
                  M.addBlock (bj, bi, new Matrix3x6Block());
               }
            }
         }
      }
      if (myUseConsistentMass) {
         for (int i = 0; i < myNodes.size(); i++) {
            FemNode3d node = myNodes.get(i);
            for (FemNodeNeighbor nbr : getNodeNeighbors(node)) {
               nbr.addSolveBlocks (M, node);
            }
         }
      }
   }

   /**
    * Computes the coupling mass between this model's frame coordinates and a
    * specific frame-relative node. This is a 3x6 matrix with the form
    *
    * [ m R^T   - m R^T [c] ]
    *
    * where R is the frame's orientation, c is the node's local position (
    * rotated into frame coodinates), and m is the node's mass.
    */
   private void setCouplingMass (
      Matrix3x6Block blk, double m, RotationMatrix3d R, Vector3d c) {

      blk.m00 = m*R.m00;
      blk.m01 = m*R.m10;
      blk.m02 = m*R.m20;
      blk.m10 = m*R.m01;
      blk.m11 = m*R.m11;
      blk.m12 = m*R.m21;
      blk.m20 = m*R.m02;
      blk.m21 = m*R.m12;
      blk.m22 = m*R.m22;

      double x = m*c.x;
      double y = m*c.y;
      double z = m*c.z;

      blk.m03 = y*R.m20 - z*R.m10;
      blk.m13 = y*R.m21 - z*R.m11;
      blk.m23 = y*R.m22 - z*R.m12;
      blk.m04 = z*R.m00 - x*R.m20;
      blk.m14 = z*R.m01 - x*R.m21;
      blk.m24 = z*R.m02 - x*R.m22;
      blk.m05 = x*R.m10 - y*R.m00;
      blk.m15 = x*R.m11 - y*R.m01;
      blk.m25 = x*R.m12 - y*R.m02;
   }

   /**
    * Scale the masses of the nodes that are connected to the frame,
    * in order to ensure that the mass matrix is non-singular.
    */
   private void scaleFrameNodeMasses (
      SparseBlockMatrix M, VectorNd f, double s) {

      int bf = myFrame.getSolveIndex();
      FemNode3d[] nodes = myFrameConstraint.getElement().getNodes();
      double[] fbuf = f.getBuffer();

      int bk;
      for (int k=0; k<nodes.length; k++) {
         if ((bk = nodes[k].getLocalSolveIndex()) != -1) {
            M.getBlock (bk, bk).scale (s);
            M.getBlock (bf, bk).scale (s);
            M.getBlock (bk, bf).scale (s);

            // scale fictitious force terms for node
            int idx = M.getBlockRowOffset (bk);
            fbuf[idx++] *= s;
            fbuf[idx++] *= s;
            fbuf[idx++] *= s;
         }
      }
   }

   @Override
   public void getMassMatrixValues (
      SparseNumberedBlockMatrix M, VectorNd f, double t) {

      int bk;

      if (!myFrameRelativeP) {

         if (myUseConsistentMass) {
            // zero mass values for all node neighbours
            for (FemNode3d node : myNodes) {
               for (FemNodeNeighbor nbr : getNodeNeighbors(node)) {
                  nbr.myMass00 = 0;
               }
            }
            // compute mass value for each node neighbour and add to
            // mass matrix
            for (FemElement3dBase e : myAllElements) {
               e.addConsistentMass (M);
            }
         }
         else {
            // lumped mass
            for (int k=0; k<myNodes.size(); k++) {
               FemNode3d n = myNodes.get(k);
               if ((bk = n.getSolveIndex()) != -1) {
                  n.getEffectiveMass (M.getBlock (bk, bk), t);
               }
               if (n.hasDirector()) {
                  BackNode3d b = n.getBackNode();
                  if ((bk = b.getSolveIndex()) != -1) {
                     b.getEffectiveMass (M.getBlock (bk, bk), t);
                  }
               }
            }
         }
         // mass forces for both the consistent and lumped mass formulations
         // are zero, so just zero the relevant section of f.
         // assume no solve indices are -1, and all nodes have size 3 
         int k0 = M.getBlockRowOffset (myNodes.get(0).getSolveIndex());
         int nk = 0;
         for (int k=0; k<myNodes.size(); k++) {
            nk += myNodes.get(k).hasDirector() ? 6 : 3; 
         }
         for (int k=k0; k<nk; k++) {
            f.set (k, 0);
         }
      }
      else {
         // frame relative case - not supported yet for shell elements

         for (int k=0; k<myNodes.size(); k++) {
            DynamicComponent fn = myNodes.get(k).getFrameNode();
            if ((bk = fn.getSolveIndex()) != -1) {
               fn.getEffectiveMass (M.getBlock (bk, bk), t);
               fn.getEffectiveMassForces (f, t, M.getBlockRowOffset (bk));
            }
         }        

         Vector3d wbod = new Vector3d(); // angular velocity in body coords
         RotationMatrix3d R = myFrame.getPose().R;
         double[] fbuf = f.getBuffer();

         wbod.inverseTransform (R, myFrame.getVelocity().w);
         Vector3d w = myFrame.getVelocity().w;

         // update inertia in Frame
         double mass = 0;
         Point3d com = new Point3d();
         SymmetricMatrix3d J = new SymmetricMatrix3d();

         // extra fictitious forces for spatial inertia due to nodal velocity
         Vector3d fv = new Vector3d();
         Vector3d fw = new Vector3d();
         Vector3d fn = new Vector3d();
         Vector3d tmp = new Vector3d();

         Point3d c = new Point3d(); // local node position rotated to world
         Vector3d v = new Vector3d(); // local node velocity rotated to world

         int bf = myFrame.getSolveIndex();

         for (int k=0; k<myNodes.size(); k++) {
            FemNode3d n = myNodes.get(k);
            DynamicComponent dc = n.getFrameNode();

            if ((bk = dc.getSolveIndex()) != -1) {
               c.transform (R, n.getLocalPosition());
               v.transform (R, n.getLocalVelocity());
               double m = dc.getEffectiveMass();
               com.scaledAdd (m, c);
               mass += m;
               SpatialInertia.addPointRotationalInertia (J, m, c);

               if (useFrameRelativeCouplingMasses) {
                  Matrix3x6Block blk   = (Matrix3x6Block)M.getBlock (bk, bf);
                  Matrix6x3Block blkT  = (Matrix6x3Block)M.getBlock (bf, bk);
                  setCouplingMass (blk, m, R, c);

                  blkT.transpose (blk);

                  // compute fictitious forces for nodes, and accumulate nodal
                  // velocity fictitious force terms for spatial inertia

                  tmp.cross (w, v);        // tmp = 2*m (w X v)
                  tmp.scale (2*m);

                  fv.add (tmp);               // fv += 2*m (w X v)
                  fw.crossAdd (c, tmp, fw);  // fw += 2*m (c X w X v)

                  fn.set (tmp);               // fn = 2*m (w X v)

                  tmp.cross (w, c);        // tmp = m*w X c
                  tmp.scale (m);
                  fn.crossAdd (w, tmp, fn);// fn += m (w X w X c)
                  fn.inverseTransform (R);

                  // set fictitious force terms for node
                  int idx = M.getBlockRowOffset (bk);
                  fbuf[idx++] = -fn.x;
                  fbuf[idx++] = -fn.y;
                  fbuf[idx++] = -fn.z;
               }
            }
         }

         com.scale (1/mass);
         SpatialInertia.addPointRotationalInertia (J, -mass, com);

         SpatialInertia S = new SpatialInertia();
         S.set (mass, J, com);
         S.inverseTransform (R); // Frame keeps inertia in local coords
         myFrame.setInertia (S);

         myFrame.getMass (M.getBlock (bf, bf), t);
         myFrame.getEffectiveMassForces (f, t, M.getBlockRowOffset (bf));

         if (useFrameRelativeCouplingMasses) {
            int idx = M.getBlockRowOffset (bf);
            fbuf[idx++] -= fv.x;
            fbuf[idx++] -= fv.y;
            fbuf[idx++] -= fv.z;
            fbuf[idx++] -= fw.x;
            fbuf[idx++] -= fw.y;
            fbuf[idx++] -= fw.z;
         }

         if (frameMassFraction != 0) {
            scaleFrameNodeMasses (M, f, 1.0-frameMassFraction);
         }
      }
   }

   private void zero6Vector (double[] vec) {
      vec[0] = 0;
      vec[1] = 0;
      vec[2] = 0;
      vec[3] = 0;
      vec[4] = 0;
      vec[5] = 0;
   }

   private void zero3Vector (double[] vec) {
      vec[0] = 0;
      vec[1] = 0;
      vec[2] = 0;
   }

   private void scaledAdd (Wrench wr, double s, double[] vec, int idx) {
      wr.f.x += s*vec[idx++];
      wr.f.y += s*vec[idx++];
      wr.f.z += s*vec[idx++];
      wr.m.x += s*vec[idx++];
      wr.m.y += s*vec[idx++];
      wr.m.z += s*vec[idx++];
   }

   private void setFromTwist (double[] vec, int idx, Twist tw) {
      vec[idx++] = tw.v.x;
      vec[idx++] = tw.v.y;
      vec[idx++] = tw.v.z;
      vec[idx++] = tw.w.x;
      vec[idx++] = tw.w.y;
      vec[idx++] = tw.w.z;
   }

   @Override
   public void mulInverseMass (
      SparseBlockMatrix M, VectorNd a, VectorNd f) {

      double[] abuf = a.getBuffer();
      double[] fbuf = f.getBuffer();
      int asize = a.size();

      if (M.getAlignedBlockRow (asize) == -1) {
         throw new IllegalArgumentException (
            "size of 'a' not block aligned with 'M'");
      }
      if (f.size() < asize) {
         throw new IllegalArgumentException (
            "size of 'f' is less than the size of 'a'");
      }
      int bf = myFrame.getSolveIndex();
      int bk;

      if (myFrameRelativeP && bf < asize) {
         int fidx = M.getBlockRowOffset (bf);
         Wrench wtmp = new Wrench();
         double[] tmp6 = new double[6];
         for (int i=0; i<myNodes.size(); i++) {
            FemNode3d n = myNodes.get(i);
            if ((bk=n.getLocalSolveIndex()) != -1) {
               int idx = M.getBlockRowOffset (bk);
               if (idx < asize) {
                  MatrixBlock Mfk = M.getBlock (bf, bk);
                  zero6Vector (tmp6);
                  Mfk.mulAdd (tmp6, 0, fbuf, idx);
                  Matrix3x3Block Mkk = (Matrix3x3Block)M.getBlock(bk, bk);
                  // XXX do we want to use n.mulInverseEffectiveMass?
                  scaledAdd (wtmp, -1/Mkk.m00, tmp6, 0);
               }
            }
         }
         scaledAdd (wtmp, 1, fbuf, fidx);
         // XXX do we need to use getBlock (bf, bf)???
         Matrix6dBlock Mff = (Matrix6dBlock)M.getBlock (bf, bf);
         SpatialInertia S = new SpatialInertia ();
         S.set (Mff);
         Twist ttmp = new Twist();
         S.mulInverse (ttmp, wtmp);
         setFromTwist (abuf, fidx, ttmp);
         double[] tmp3 = new double[3];
         for (int i=0; i<myNodes.size(); i++) {
            FemNode3d n = myNodes.get(i);
            if ((bk=n.getLocalSolveIndex()) != -1) {
               int idx = M.getBlockRowOffset (bk);
               if (idx < asize) {
                  MatrixBlock Mkf = M.getBlock (bk, bf);
                  Matrix3x3Block Mkk = (Matrix3x3Block)M.getBlock(bk, bk);
                  double minv = 1/Mkk.m00;
                  zero3Vector (tmp3);
                  Mkf.mulAdd (tmp3, 0, abuf, fidx);
                  abuf[idx++] = minv*(fbuf[idx] - tmp3[0]);
                  abuf[idx++] = minv*(fbuf[idx] - tmp3[1]);
                  abuf[idx++] = minv*(fbuf[idx] - tmp3[2]);
               }
            }
         }
      }
      else {
         for (int i=0; i<myNodes.size(); i++) {
            FemNode3d n = myNodes.get(i);
            if ((bk=n.getLocalSolveIndex()) != -1) {
               int idx = M.getBlockRowOffset (bk);
               if (idx < asize) {
                  n.mulInverseEffectiveMass (
                     M.getBlock(bk, bk), abuf, fbuf, idx);
               }
            }
         }
      }
   }

   @Override
   protected void updateLocalAttachmentPos() {
      super.updateLocalAttachmentPos();
      for (FemAttachedFrame frm : myAttachedFrames) {
         frm.myNodeAttachment.updatePosStates();
      }
   }

   protected void recursivelyGetAttachments (
      CompositeComponent comp, List<DynamicAttachment> list) {
      for (int i=0; i<comp.numComponents(); i++) {
         ModelComponent c = comp.get (i);
         if (c instanceof HasAttachments) {
            ((HasAttachments)c).getAttachments (list);
         }
         if (c instanceof CompositeComponent) {
            recursivelyGetAttachments ((CompositeComponent)c, list);
         }
      }
   }

   public void getAttachments (List<DynamicAttachment> list, int level) {
      super.getAttachments (list, level);
      recursivelyGetAttachments (myAttachedFrames, list);
      for (FemNode3d n : myNodes) {
         DynamicAttachment fa = n.getFrameAttachment();            
         if (fa != null) {
            list.add (fa);
         }
      }
   }
   
   /* --- Misc Methods --- */

   public void dispose() {
   }

   /**
    * Return BV tree for those who know what to do with it
    */
   @Override
   public BVTree getBVTree () {
      return super.getBVTree ();
   }
}

/**

Optimization of Jacobian Computation at Integration Points
----------------------------------------------------------

Jacobians and their determinants are computed at integration points and are
required within the following methods (where the -> indicates subsequent
calling methods:

computePressuresAndRinv() - JacobianDeterminant if npvals > 1  
   -> computeStressAndStiffness (FemElement3dBase e)
      -> FemModel3d.updateStressAndStiffness()

computeVolumes() JacobianDeterminant - dv (detJ*weight) stored in idat.dv
   -> FemModel.updateVolume()
      -> FemModel3d.updateConstraints(); - on demand
      -> FemModel3d.updateStressAndStiffness(); - on demand
      -> FemModel3d.getBilateralInfo(); - on demand
   -> FemModel3d.updateVolumeAndCheckForInversion()
      -> FemModel3d.recursivelyFinalizeAdvance()

DeformedPoint.setFromIntegrationPoint() - Jacobian
   -> computeStressAndStiffness (FemElement3dBase e)
      -> FemModel3d.updateStressAndStiffness()

IntegrationPoint.computeGradient() - Jacobian
   -> StiffnessWarper.computeWarpingRotation();
   -> getNodalDeformationGradients() - (not currently used)

IntegrationPoint.computeInverseJacobian() - Jacobian
   -> computeAvgGNx(FemElement3d)
      -> updateHardElementIncompInfo
         -> updateHardIncompInfo()
            -> FemModel3d.updateConstraints()
   -> updateHardNodalIncompInfo()
      -> updateHardIncompInfo()
         -> FemModel3d.updateConstraints()

In brief, Jacobians are needed within the main per-element stress/stiffness
loop, but also when computing hard incompressibility constraints, which happens
outside this loop. Therefere, the most optimal strategy might be to store the
Jacobian and its determinant in IntegrationData, and update it in accordance
with myVolumeValid.

Right now, detJ*weight is stored as dv in IntegrationData, where it is used
(for soft NODAL incompressibility) within updateStressAndStiffness() by
updateNodalPressures(). The subsequent pressures are then used within the main
per-element stress/stiffness loop.

*/
/**

Frame support TODO:

    Attachment structure changes on:

        Adding a node

        changing node dynamic 

        changing node attachment

    Implement correct handling of node mass

 */
