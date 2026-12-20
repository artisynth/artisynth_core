/**
 * Copyright (c) 2014, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;

import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.HashSet;

import maspack.geometry.GeometryTransformer;
import maspack.matrix.AxisAngle;
import maspack.matrix.Line;
import maspack.matrix.Matrix;
import maspack.matrix.Matrix6d;
import maspack.matrix.Matrix3d;
import maspack.matrix.Matrix6x1Block;
import maspack.matrix.Matrix6x2Block;
import maspack.matrix.Matrix3x6;
import maspack.matrix.Matrix6x3;
import maspack.matrix.MatrixNd;
import maspack.matrix.Matrix6dBlock;
import maspack.matrix.Matrix6x3Block;
import maspack.matrix.MatrixBlock;
import maspack.matrix.MatrixBlockBase;
import maspack.matrix.Point3d;
import maspack.matrix.Quaternion;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.RotationMatrix3d;
import maspack.matrix.SparseBlockMatrix;
import maspack.matrix.SparseNumberedBlockMatrix;
import maspack.matrix.Vector3d;
import maspack.matrix.VectorNd;
import maspack.properties.PropertyList;
import maspack.properties.PropertyMode;
import maspack.properties.PropertyUtils;
import maspack.properties.HasProperties;
import maspack.render.RenderList;
import maspack.render.RenderProps;
import maspack.render.RenderableUtils;
import maspack.render.Renderer;
import maspack.render.Renderer.AxisDrawStyle;
import maspack.spatialmotion.SpatialInertia;
import maspack.spatialmotion.Twist;
import maspack.spatialmotion.Wrench;
import maspack.util.DataBuffer;
import maspack.util.NumberFormat;
import maspack.util.ReaderTokenizer;
import maspack.properties.HierarchyNode;

import artisynth.core.mechmodels.MotionTarget.TargetActivity;
import artisynth.core.modelbase.ComponentChangeEvent;
import artisynth.core.modelbase.ContactPoint;
import artisynth.core.modelbase.CopyableComponent;
import artisynth.core.mechmodels.DynamicComponent;
import artisynth.core.modelbase.CompositeComponent;
import artisynth.core.modelbase.ComponentListImpl;
import artisynth.core.modelbase.ComponentUtils;
import artisynth.core.modelbase.HasPoseComponent;
import artisynth.core.modelbase.HasPosition;
import artisynth.core.modelbase.ModelComponent;
import artisynth.core.modelbase.ModelComponentBase;
import artisynth.core.modelbase.RenderableComponentList;
import artisynth.core.modelbase.StructureChangeEvent;
import artisynth.core.modelbase.Traceable;
import artisynth.core.modelbase.TransformGeometryContext;
import artisynth.core.modelbase.TransformableGeometry;
import artisynth.core.util.ScalableUnits;
import artisynth.core.util.ScanToken;

public class Frame extends DynamicComponentBase
   implements TransformableGeometry, ScalableUnits, DynamicComponent,
              Traceable, MotionTargetComponent, CopyableComponent,
              HasPoseComponent, HasPosition, CollidableDynamicComponent,
              PointAttachable, FrameAttachable, ContactMaster,
              CompositeComponent, IsMarkable {

   public static boolean dynamicVelInWorldCoords = true;

   protected static final Vector3d zeroVect = new Vector3d();

   protected FrameState myState = new FrameState();
   protected FrameTarget myTarget = null;
   protected TargetActivity myTargetActivity = TargetActivity.Auto;
   protected Quaternion myQvel = new Quaternion();

   protected Wrench myForce;
   protected Wrench myExternalForce;
   public RigidTransform3d myRenderFrame; // public for debugging
   double myAxisLength = 0;
   protected static final AxisDrawStyle DEFAULT_AXIS_RENDER_STYLE =
      AxisDrawStyle.LINE;
   protected AxisDrawStyle myAxisDrawStyle = DEFAULT_AXIS_RENDER_STYLE;
   protected MatrixBlock mySolveBlock;
   protected int mySolveBlockNum = -1;
   // protected Activity myActivity = Activity.Unknown;
   protected boolean mySolveBlockValidP = false;
   protected Point3d myTmpPos = new Point3d();
   protected double myFrameDamping = 0;
   protected PropertyMode myFrameDampingMode = PropertyMode.Inherited;
   protected double myRotaryDamping = 0;
   protected PropertyMode myRotaryDampingMode = PropertyMode.Inherited;

   // attributes for CompositeComponent
   protected ComponentListImpl<ModelComponent> myComponents;
   protected NavpanelDisplay myDisplayMode = NavpanelDisplay.NORMAL;

   protected PointList<FrameMarker> myMarkers; // markers attached to the frame
   protected RenderableComponentList<FrameAttachedFrame> myAttachedFrames; // frames attached to this frame

   public static PropertyList myProps =
      new PropertyList (Frame.class, DynamicComponentBase.class);

   protected Wrench myBodyForce = new Wrench(); // preallocated temporary

   //protected MeshComponentList<RigidMeshComp> myMeshList;

   static {
      myProps.get("renderProps").setDefaultValue(defaultRenderProps(null));
      myProps.add (
         "pose * *", "pose state", null, "NE NW");
      myProps.add (
         "position", "position of the body coordinate frame",null,"NW");
      myProps.add (
         "orientation",
         "body orientation in axis-angle (degrees) format", null, "NW");
      myProps.add ("velocity * *", "velocity state", null, "NW");
      
      myProps.add (
         "targetPose", "target pose", RigidTransform3d.IDENTITY, "NE NW");
      myProps.add (
         "targetPosition", "target position of the body coordinate frame", 
         Point3d.ZERO, "NW");
      myProps.add (
         "targetOrientation", "target orientation for the body coordinate frame",
         AxisAngle.IDENTITY, "NW");
      myProps.add (
         "targetVelocity", "velocity target", Twist.ZERO, "NW");
      myProps.add (
         "targetActivity", "specifies which targets are active",
         TargetActivity.Auto, "NW");
      
      myProps.addReadOnly (
         "force", "total force wrench", "NW");
      myProps.addReadOnly (
         "transForce", "translational component of total force wrench", "NW");
      myProps.addReadOnly (
         "moment", "moment component total force wrench", "NW");
      myProps.add (
         "externalForce * *", "external force wrench", null, "NW");
      myProps.add (
         "axisLength * *", "length of rendered frame axes", 1f);
      myProps.add (
         "axisDrawStyle", "rendering style for the frame axes",
         DEFAULT_AXIS_RENDER_STYLE);
      myProps.addInheritable (
         "frameDamping:Inherited", "intrinsic translational damping", 0.0);
      myProps.addInheritable (
         "rotaryDamping:Inherited", "intrinsic rotational damping", 0.0);
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   public Frame() {
      myState = new FrameState();
      myForce = new Wrench();
      myExternalForce = new Wrench();
      myRenderFrame = new RigidTransform3d();
      mySolveBlockValidP = false;
      initializeChildComponents();
   }

   protected void initializeChildComponents() {
      myComponents = 
         new ComponentListImpl<ModelComponent>(ModelComponent.class, this);

      myMarkers =
         new PointList<FrameMarker>(FrameMarker.class, "markers");
      add (myMarkers);
      myAttachedFrames =
         new RenderableComponentList<FrameAttachedFrame>(
            FrameAttachedFrame.class, "attachedFrames");
      add (myAttachedFrames);
   }

   public Frame (RigidTransform3d X) {
      this();
      setPose (X);
   }

   /**
    * Creates a named frame with a specified pose.
    *
    * @param name name of the frame
    * @param X pose of the frame, in world coordinates
    */
   public Frame (String name, RigidTransform3d X) {
      this (X);
      setName (name);
   }

   public Wrench getForce() {
      return myForce;
   }

   public void getForce (Wrench wr) {
      wr.set (myForce);
   }

   public void getBodyForce (Wrench wr) {
      wr.inverseTransform (myState.XFrameToWorld.R, myForce);
   }

   public Vector3d getTransForce() {
      return myForce.f;
   }

   public Vector3d getMoment() {
      return myForce.m;
   }

   public void setForce (Wrench w) {
      myForce.set (w);
   }

   public void addForce (Wrench w) {
      myForce.add (w);
   }

   public Wrench getExternalForce() {
      return myExternalForce;
   }

   public void setExternalForce (Wrench w) {
      myExternalForce.set (w);
   }
   
   public void addExternalForce (Wrench w) {
      myExternalForce.add(w);
   }
   
   public void addScaledExternalForce (double s, Wrench w) {
      myExternalForce.scaledAdd(s, w);
   }

   public Twist getVelocity() {
      return myState.getVelocity();
   }

   public void getVelocity(Twist v) {
      v.set (myState.getVelocity());
   }

   public void setVelocity (Twist v) {
      myState.setVelocity (v);
      updateVelState();
   }

   public void setVelocity (
      double vx, double vy, double vz, double wx, double wy, double wz) {
      setVelocity (new Twist (vx, vy, vz, wx, wy, wz));
   }

   public void setPose (RigidTransform3d XFrameToWorld) {
      myState.setPose (XFrameToWorld);
      updatePosState();
   }
   
   public void transformPose (RigidTransform3d T) {
      RigidTransform3d TFW = new RigidTransform3d();
      TFW.mul (T, myState.getPose());
      myState.setPose (TFW);
      updatePosState();
   }

   public RigidTransform3d getPose() {
      return myState.XFrameToWorld;
   }

   public void getPose (RigidTransform3d XFrameToWorld) {
      myState.getPose (XFrameToWorld);
   }

   public Point3d getPosition() {
      return new Point3d (myState.XFrameToWorld.p);
   }

   public void setPosition (Point3d pos) {
      myState.setPosition (pos);
      updatePosState();
   }

   public AxisAngle getOrientation() {
      return myState.getAxisAngle();
   }

   public void getOrientation(AxisAngle axisAng) {
      axisAng.set(myState.getAxisAngle());
   }

   public void setOrientation (AxisAngle axisAng) {
      RigidTransform3d X = new RigidTransform3d (myState.XFrameToWorld);
      X.R.setAxisAngle (axisAng);
      setPose (X);
   }

   public Quaternion getRotation() {
      return myState.getRotation();
   }

   public void setRotation (Quaternion q) {
      myState.setRotation (q);
      updatePosState();
   }

//   public void updatePose() {
//      myState.updatePose();
//   }

   /**
    * {@inheritDoc}
    */
   public void applyGravity (Vector3d gacc) {
      // subclasses with non-zero inertia must override this method
   }

   public double getAxisLength() {
      return myAxisLength;
   }

   public void setAxisLength (double len) {
      myAxisLength = Math.max (0, len);
   }

   public AxisDrawStyle getAxisDrawStyle() {
      return myAxisDrawStyle;
   }

   public void setAxisDrawStyle (AxisDrawStyle style) {
      myAxisDrawStyle = style;
   }

   /**
    * Computes the position, in world coordinates, of a point attached to this
    * frame.
    * 
    * @param pos
    * returns the point position
    * @param loc
    * position of the point, in body coordinates
    */
   // 2 refs
   public void computePointPosition (Vector3d pos, Point3d loc) {
      pos.transform (myState.XFrameToWorld.R, loc);
      pos.add (myState.XFrameToWorld.p);
   }

   /**
    * Computes the location, in body coordinates, of a point whose position
    * is given in world coordinates. This is the inverse computation
    * of {@link #computePointPosition}.
    * 
    * @param loc
    * returns the point location
    * @param pos
    * position of the point, in world coordinates
    */
   // 13 refs
   public void computePointLocation (Vector3d loc, Vector3d pos) {
      loc.sub (pos, myState.XFrameToWorld.p);
      loc.inverseTransform (myState.XFrameToWorld.R);
   }

   /**
    * Computes the velocity, in world coordinates, of a point attached to this
    * frame.
    * 
    * @param vel
    * returns the point velocity
    * @param loc
    * position of the point, in body coordinates
    */
   // 5 refs
   public void computePointVelocity (Vector3d vel, Vector3d loc) {
      Twist frameVel = myState.getVelocity();
      // use vel to store loc transformed into world coords
      vel.transform (myState.XFrameToWorld.R, loc);
      vel.crossAdd (frameVel.w, vel, frameVel.v);
   }

   public void computePointPosVel (
      Point3d pos, Vector3d vel, MatrixBlock J, Vector3d dv, Point3d loc) {
      
      computePointPosition (pos, loc);
      computePointVelocity (vel, loc);
      
      if (J != null) {
         computeWorldPointForceJacobian (J, loc);
      }
      if (dv != null) {
         computePointCoriolis (dv, loc);
      }
   }
   
   public void computeFramePosition (
      RigidTransform3d TFW, RigidTransform3d TFL) {
      TFW.mul (getPose(), TFL);
   }
   
   public void computeFrameLocation (
      RigidTransform3d TFL, RigidTransform3d TFW) {
      TFL.mulInverseLeft (getPose(), TFW);
   }
   
   public void computeFrameVelocity (Twist vel, RigidTransform3d TFL) {
      computePointVelocity (vel.v, TFL.p);
      vel.w.set (getVelocity().w);      
   }
   
   public void computeFramePosVel (
      RigidTransform3d TFW, Twist vel, MatrixBlock J, Twist dv,
      RigidTransform3d TFL) {
      
      computeFramePosition (TFW, TFL);
      computeFrameVelocity (vel, TFL);
      if (J != null) {
         computeFrameFrameJacobian (J, TFL);
      }
      if (dv != null) {
         // TODO XXX FINISH
         dv.setZero();
      }
   }
   
   protected void computeFrameFrameJacobian (
      MatrixBlock J, RigidTransform3d TFL) {
      
      Vector3d pFLw = new Vector3d();
      pFLw.transform (getPose().R, TFL.p);      
      Matrix3d PX = new Matrix3d();
      PX.setSkewSymmetric (pFLw);
      
      if (J instanceof Matrix6dBlock) {
         Matrix6dBlock blk = (Matrix6dBlock)J;
         blk.setSubMatrix00 (RotationMatrix3d.IDENTITY);
         blk.setSubMatrix03 (Matrix3d.ZERO);
         blk.setSubMatrix30 (PX);
         blk.setSubMatrix33 (RotationMatrix3d.IDENTITY);
      }
      else {
         throw new IllegalArgumentException (
            "J is not an nstance of Matrix6x6Block; is " + J.getClass());         
      }
   }
      
//   /**
//    * Adds a point mass to a matrix that contains the spatial
//    * inertia for this Frame.
//    *
//    * @param M matrix containing existing spatial inertia
//    * @param m mass of the point
//    * @param loc location of the point (in local frame coordinates)
//    */
//   public void addPointMass (Matrix M, double m, Vector3d loc) {
//      SpatialInertia.addPointMass (M, m, loc);
//   }

   /**
    * Computes the force Jacobian, in world coordinates, for a point attached
    * to this frame. If the velocity state size (vsize) of this frame is 6,
    * then GT should be an instance of Matrix6x3Block. Otherwise, it should be
    * an instance of MatrixNdBlock with a size of vsize x 3.
    * 
    * For the Matrix6x3Block case, the Jacobian is a 6x3 matrix with 
    * the following form:
    * <pre>
    * [     I     ]
    * [           ]
    * [ [ R loc ] ]
    * </pre>
    * where I is the 3x3 identity matrix, R is the frame orientation matrix,
    * and [ x ] denotes the 3x3 skew-symmetric cross product matrix.
    *
    * @param GT returns the force Jacobian
    * @param loc
    * position of the point, in body coordinates
    */
   // 1 ref
    protected void computeWorldPointForceJacobian (MatrixBlock GT, Point3d loc) {
       Matrix6x3Block blk;
       try {
          blk = (Matrix6x3Block)GT;
       }
       catch (ClassCastException e) {
          throw new IllegalArgumentException (
             "GT is not an instance of Matrix6x3Block, is "+GT.getClass());
       }       
       RotationMatrix3d R = getPose().R;
       blk.setZero();
       blk.m00 = 1;
       blk.m11 = 1;
       blk.m22 = 1;

       double lxb = loc.x;
       double lyb = loc.y;
       double lzb = loc.z;
         
       double lxw = R.m00*lxb + R.m01*lyb + R.m02*lzb;
       double lyw = R.m10*lxb + R.m11*lyb + R.m12*lzb;
       double lzw = R.m20*lxb + R.m21*lyb + R.m22*lzb;

       blk.m40 =  lzw;
       blk.m50 = -lyw;
       blk.m51 =  lxw;
       
       blk.m31 = -lzw;
       blk.m32 =  lyw;
       blk.m42 = -lxw;
    }

   /**
    * Computes the velocity derivative of a point attached to this frame
    * that is due to the current velocity of the frame.
    * 
    * @param cor
    * returns the point Coriolis term (in world coordinates)
    * @param loc
    * position of the point, in body coordinates
    */
   // 1 ref
   public void computePointCoriolis (Vector3d cor, Vector3d loc) {
      Twist tw = getVelocity();

      cor.transform (getPose().R, loc);
      cor.cross (tw.w, cor);
      cor.cross (tw.w, cor);      
   }

   /**
    * Adds to <code>wr</code> the wrench arising from applying a force
    * <code>f</code> on a point <code>loc</code>.
    *
    * @param wr wrench in which force is accumulated (world coordinates
    * @param loc location of the point (body coordinates)
    * @param f force applied to the point (world coordinates)
    */
   public void addPointForce (Wrench wr, Point3d loc, Vector3d f) {
      // transform position to world coordinates
      myTmpPos.transform (myState.XFrameToWorld.R, loc);
      wr.f.add (f);
      wr.m.crossAdd (myTmpPos, f, wr.m);
   }

   /**
    * Adds to this body's forces the wrench arising from applying a force
    * <code>f</code> on an attached point.
    *
    * @param loc location of the point (body coordinates)
    * @param f force applied to the point (world coordinates)
    */
   public void addPointForce (Point3d loc, Vector3d f) {
      addPointForce (myForce, loc, f);
   }
   
   /**
    * Adds to this body's forces the wrench arising from applying a wrench
    * <code>f</code> on an attached frame.
    *
    * @param TFL location of the frame with respect to the body
    * @param wr 6 DOF force applied to the frame (world coordinates)
    */
   public void addFrameForce (RigidTransform3d TFL, Wrench wr) {
      Point3d locw = new Point3d(); // body-frame vector rotated to world
      locw.transform (myState.XFrameToWorld.R, TFL.p);
      myForce.f.add (wr.f);
      myForce.m.add (wr.m);
      myForce.m.crossAdd (locw, wr.f, myForce.m);
   }
   
   /**
    * Computes the wrench (in body coordinates) produced by applying a
    * force at a particular point.
    *
    * @param wr returns the wrench in body coordinates
    * @param f applied force at the point (world coordinates)
    * @param p location of the point on the body (body coordinates)
    * @deprecated
    */
   public void computeAppliedWrench (Wrench wr, Vector3d f, Vector3d p) {
      wr.f.inverseTransform (myState.XFrameToWorld.R, f);
      wr.m.cross (p, wr.f);
   }

   public void resetTargets() {
      if (myTarget != null) {
         myTarget.syncState (TargetActivity.None, myState);
      }      
   }

   public TargetActivity getTargetActivity () {
      if (myTarget == null) {
         return myTargetActivity;
      }
      else {
         return myTarget.getActivity();
      }
   }

   public void setTargetActivity (TargetActivity activity) {
      if (activity == null) {
         throw new IllegalArgumentException ("activity cannot be null");
      }
      if (activity == TargetActivity.None) {
         myTarget = null;
      }
      else {
         TargetActivity prevActivity = TargetActivity.None;
         if (myTarget == null) {
            myTarget = new FrameTarget (activity);
         }
         else {
            prevActivity = myTarget.getActivity();
            myTarget.setActivity (activity);
         }
         myTarget.syncState (prevActivity, myState);
      }
      myTargetActivity = activity;
   }

   protected void setDynamic (boolean dynamic) {
      if (myDynamicP && !dynamic) {
         if (myTarget != null) {
            myTarget.syncState (TargetActivity.None, myState);
         }
      }
      super.setDynamic (dynamic);
   }         

   public Point3d getTargetPosition () {
      if (myTarget == null) {
         return myState.pos;
      }
      else {
         return myTarget.getTargetPos (myState);
      }
   }

   public void setTargetPosition (Point3d pos) {
      if (myTarget == null) {
         myTarget = new FrameTarget (myTargetActivity);
         myTarget.setTargetRot (myState.rot);
      }
      myTarget.setTargetPos (pos);
   }

   public AxisAngle getTargetOrientation () {
      if (myTarget == null) {
         return myState.getAxisAngle();
      }
      else {
         return myTarget.getTargetAxisAngle (myState);
      }
   }

   public void setTargetOrientation (AxisAngle axisAng) {
      if (myTarget == null) {
         myTarget = new FrameTarget (myTargetActivity);
         myTarget.setTargetPos (myState.pos);
      }
      myTarget.setTargetRot (axisAng);
   }

   public RigidTransform3d getTargetPose () {
      if (myTarget == null) {
         return myState.XFrameToWorld;
      }
      else {
         return myTarget.getTargetPose (myState);
      }
   }

   public void setTargetPose (RigidTransform3d X) {
      if (myTarget == null) {
         myTarget = new FrameTarget (myTargetActivity);
      }
      myTarget.setTargetPos (X.p);
      myTarget.setTargetRot (X.R);
   }

   public Twist getTargetVelocity () {
      if (myTarget == null) {
         return myState.getVelocity();
      }
      else {
         return myTarget.getTargetVel (myState);
      }
   }

   public void setTargetVelocity (Twist vel) {
      if (myTarget == null) {
         myTarget = new FrameTarget (myTargetActivity);
      }
      myTarget.setTargetVel (vel);
   }

   public int getTargetVel (double[] velt, double s, double h, int idx) {
      if (myTarget == null) {
         return myState.getVel (velt, idx);
      }
      else {
         return myTarget.getTargetVel (velt, s, h, myState, idx);
      }
   }

   public int setTargetVel (double[] velt, int idx) {
      if (myTarget == null) {
         myTarget = new FrameTarget (myTargetActivity);
      }
      return myTarget.setTargetVel (velt, myState, idx);
   }

   public int getTargetPos (double[] post, double s, double h, int idx) {
      if (myTarget == null) {
         return myState.getPos (post, idx);
      }
      else {
         return myTarget.getTargetPos (post, s, h, myState, idx);
      }
   }

   public int setTargetPos (double[] post, int idx) {
      if (myTarget == null) {
         myTarget = new FrameTarget (myTargetActivity);
      }
      return myTarget.setTargetPos (post, idx);
   }

   public int addTargetJacobian (SparseBlockMatrix J, int bi) {
      if (!isControllable()) {
         throw new IllegalStateException (
            "Target frame is not controllable");
      }
      Matrix6dBlock blk = new Matrix6dBlock();
      blk.setIdentity();
      J.addBlock (bi, getSolveIndex(), blk);
      return bi++;
   }

   public double getFrameDamping() {
      return myFrameDamping;
   }

   public void setFrameDamping (double d) {
      boolean hadZeroValue = (myFrameDamping == 0); 
      myFrameDamping = d;
      myFrameDampingMode =
         PropertyUtils.propagateValue (
            this, "frameDamping", d, myFrameDampingMode);
      if (hadZeroValue != (myFrameDamping == 0)) {
         // active Jacobian status will be changed
         notifyParentOfChange (
            StructureChangeEvent.defaultStateNotChangedEvent); 
      }
   }

   public PropertyMode getFrameDampingMode() {
      return myFrameDampingMode;
   }

   public void setFrameDampingMode (PropertyMode mode) {
      boolean hadZeroValue = (myFrameDamping == 0); 
      myFrameDampingMode =
         PropertyUtils.setModeAndUpdate (
            this, "frameDamping", myFrameDampingMode, mode);
      if (hadZeroValue != (myFrameDamping == 0)) {
         // active Jacobian status will be changed
         notifyParentOfChange (
            StructureChangeEvent.defaultStateNotChangedEvent); 
      }
   }

   public double getRotaryDamping() {
      return myRotaryDamping;
   }

   public void setRotaryDamping (double d) {
      boolean hadZeroValue = (myRotaryDamping == 0);
      myRotaryDamping = d;
      myRotaryDampingMode =
         PropertyUtils.propagateValue (
            this, "rotaryDamping", d, myRotaryDampingMode);
      if (hadZeroValue != (myRotaryDamping == 0)) {
         // active Jacobian status will be changed
         notifyParentOfChange (
            StructureChangeEvent.defaultStateNotChangedEvent); 
      }
   }

   public PropertyMode getRotaryDampingMode() {
      return myRotaryDampingMode;
   }

   public void setRotaryDampingMode (PropertyMode mode) {
      boolean hadZeroValue = (myRotaryDamping == 0);
      myRotaryDampingMode =
         PropertyUtils.setModeAndUpdate (
            this, "rotaryDamping", myRotaryDampingMode, mode);
      if (hadZeroValue != (myRotaryDamping == 0)) {
         // active Jacobian status will be changed
         notifyParentOfChange (
            StructureChangeEvent.defaultStateNotChangedEvent); 
      }
   }

   /* ======== Renderable implementation ======= */

   /**
    * Returns the cached copy of this frame's pose that should be
    * used for rendering. Should not be modified.
    * 
    * @return rendering copy of the pose
    */
   public RigidTransform3d getRenderFrame() {
      return myRenderFrame;
   }
   
   static protected RenderProps defaultRenderProps(HasProperties host) {
      return RenderProps.createLineProps (host);
   }

   public RenderProps createRenderProps() {
      return defaultRenderProps (this);
   }

   public void prerender (RenderList list) {
      myRenderFrame.set (myState.XFrameToWorld);
      list.addIfVisible (myMarkers);
      list.addIfVisible (myAttachedFrames);
   }

   public void updateBounds (Vector3d pmin, Vector3d pmax) {
      myState.pos.updateBounds (pmin, pmax);
      for (FrameMarker mkr : myMarkers) {
         mkr.updateBounds(pmin, pmax);
      }
      for (FrameAttachedFrame frm : myAttachedFrames) {
         frm.updateBounds(pmin, pmax);
      }
   }

   public void render (Renderer renderer, int flags) {
      if (myAxisLength > 0) {
         renderer.drawAxes (
            myRenderFrame, myAxisDrawStyle, 
            myAxisLength, myRenderProps.getLineWidth(), 0, isSelected());
      }
   }

   public void getSelection (LinkedList<Object> list, int qid) {
   }

   public void transformGeometry (
      GeometryTransformer gtr, TransformGeometryContext context, int flags) {

      super.transformGeometry (gtr, context, flags);

      // transform the pose
      RigidTransform3d Xpose = new RigidTransform3d();
      Xpose.set (myState.XFrameToWorld);
      gtr.transform (Xpose);
      myState.setPose (Xpose);
   } 
   
   public void addTransformableDependencies (
      TransformGeometryContext context, int flags) {
      context.addTransformableDescendants (this, flags);
      //super.addTransformableDependencies (context, flags);
   }

   public void scaleDistance (double s) {
      myState.scaleDistance (s);
      if (myRenderProps != null) {
         RenderableUtils.cloneRenderProps (this);
         myRenderProps.scaleDistance (s);
      }
      myRotaryDamping *= (s * s);
      myMarkers.scaleDistance (s);
      for (FrameAttachedFrame frm : myAttachedFrames) {
         frm.scaleDistance (s);
      }
   }

   public void zeroExternalForces() {
      myExternalForce.setZero();
   }

   public void zeroForces() {
      myForce.setZero();
   }

   // public void setForcesToExternal() {
   //    myForce.set (myExternalForce);
   // }

   public void applyExternalForces() {
      myForce.add (myExternalForce);
   }

   public void applyForces (double t) {
      if (myFrameDamping != 0 || myRotaryDamping != 0) {
         Twist velBody = myState.getVelocity();
         if (myFrameDamping != 0) {
            myForce.f.scaledAdd (-myFrameDamping, velBody.v);
         }
         if (myRotaryDamping != 0) {
            myForce.m.scaledAdd (-myRotaryDamping, velBody.w);
         }
      }
   }

   public void addVelJacobian (SparseNumberedBlockMatrix S, double s) {
      if (mySolveBlockNum != -1) {
         if (myFrameDamping != 0 || myRotaryDamping != 0) {
            FrameBlock blk =
               (FrameBlock)S.getBlockByNumber (mySolveBlockNum);
            blk.addFrameDamping (s * myFrameDamping, s * myRotaryDamping);
         }
      }
   }

   public void addPosJacobian (SparseNumberedBlockMatrix S, double s) {
      // nothing to do
   }

   public void addSolveBlocks (SparseNumberedBlockMatrix S) {
      // no blocks to add (diagonal block will already have been added);
      // just set active Jacobian if needed
      if (myFrameDamping != 0 || myRotaryDamping != 0) {
         setActiveJacobian (true);
      }
   }

   public int getJacobianType() {
      return Matrix.SPD;
   }

   public void scaleMass (double s) {
      myFrameDamping *= s;
      myRotaryDamping *= s;
   }

   public MatrixBlock createMassBlock() {
      return new Matrix6dBlock();
   }

   public boolean isMassConstant() {
      return true;
   }

   public double getMass (double t) {
      return 0;
   }

   public void getMass (Matrix M, double t) {
      doGetInertia (M, SpatialInertia.ZERO);
   }

   public double getEffectiveMass() {
      return 0;
   }
   
   public void getEffectiveMass (Matrix M, double t) {
      doGetInertia (M, SpatialInertia.ZERO);
   }

   public int mulInverseEffectiveMass (
      Matrix M, double[] a, double[] f, int idx) {
      a[idx++] = 0;
      a[idx++] = 0;
      a[idx++] = 0;
      a[idx++] = 0;
      a[idx++] = 0;
      a[idx++] = 0;
      return idx;
   }

   public void resetEffectiveMass() {
   }

   /**
    * Adds a point mass to the effective spatial inertia for this Frame.
    *
    * @param m mass of the point
    * @param loc location of the point (in local frame coordinates)
    */
   public void addEffectivePointMass (double m, Vector3d loc) {
      // subclasses must override if necessary; Frame itself has no inertia
   }

   /**
    * Adds a frame inertia to the effective spatial inertia for this Frame.
    *
    * @param M spatial inertia to be added
    * @param TFL0 location of the inertia (in local frame coordinates)
    */
   public void addEffectiveFrameMass (SpatialInertia M, RigidTransform3d TFL0) {
      // subclasses must override if necessary; Frame itself has no inertia
   }

   public int getEffectiveMassForces (VectorNd f, double t, int idx) {
      double[] buf = f.getBuffer();
      buf[idx++] = 0;
      buf[idx++] = 0;
      buf[idx++] = 0;
      buf[idx++] = 0;
      buf[idx++] = 0;
      buf[idx++] = 0;
      return idx;
   }

   protected void doGetInertia (Matrix M, Matrix6d SI) {
      if (M instanceof Matrix6d) {
         ((Matrix6d)M).set (SI);
      }
      else {
         throw new IllegalArgumentException ("Matrix not instance of Matrix6d");
      }
   }

   public void addSolveBlock (SparseNumberedBlockMatrix S) {
      int bi = getSolveIndex();
      FrameBlock blk = new FrameBlock (this);
      mySolveBlockNum = S.addBlock (bi, bi, blk);
      mySolveBlock = blk;
   }

   public void setState (Frame frame) {
      myState.set (frame.myState);
      updatePosState();
      updateVelState();
   }
   
   public int getPosState (double[] buf, int idx) {
      idx = myState.getPos (buf, idx);
      return idx;
   }

   public int setPosState (double[] buf, int idx) {
      idx = myState.setPos (buf, idx);
      updatePosState();
      return idx;
   }

   public void addPosImpulse (
      double[] xbuf, int xidx, double h, double[] vbuf, int vidx) {

      Twist vel = new Twist();
      vel.v.x = vbuf[vidx++];
      vel.v.y = vbuf[vidx++];
      vel.v.z = vbuf[vidx++];
      vel.w.x = vbuf[vidx++];
      vel.w.y = vbuf[vidx++];
      vel.w.z = vbuf[vidx++];   

      // XXX streamline this. This is only in the form it is to preserve exact
      // numeric compatibility with older code.

      RigidTransform3d X = new RigidTransform3d();
      X.p.set (xbuf[xidx], xbuf[xidx+1], xbuf[xidx+2]);
      Quaternion rot =
         new Quaternion (xbuf[xidx+3], xbuf[xidx+4], xbuf[xidx+5], xbuf[xidx+6]);
      rot.normalize();
      X.R.set (rot);

      if (dynamicVelInWorldCoords) {
         vel.extrapolateTransformWorld (X, h);
      }
      else {
         vel.extrapolateTransform (X, h);
      }
      rot.set (X.R);

      xbuf[xidx++] = X.p.x;
      xbuf[xidx++] = X.p.y;
      xbuf[xidx++] = X.p.z;

      xbuf[xidx++] = rot.s;
      xbuf[xidx++] = rot.u.x;
      xbuf[xidx++] = rot.u.y;
      xbuf[xidx++] = rot.u.z;
   }

   public int getPosDerivative (double[] dxdt, int idx) {
      dxdt[idx++] = myState.vel.v.x;
      dxdt[idx++] = myState.vel.v.y;
      dxdt[idx++] = myState.vel.v.z;
      myState.rotDerivative (myQvel);
      dxdt[idx++] = myQvel.s;
      dxdt[idx++] = myQvel.u.x;
      dxdt[idx++] = myQvel.u.y;
      dxdt[idx++] = myQvel.u.z;
      return idx;
   }

   public int getVelState (double[] buf, int idx) {
      if (dynamicVelInWorldCoords) {
         idx = myState.getVel (buf, idx);
      }
      else {
         idx = myState.getBodyVel (buf, idx, new Twist());
      }
      return idx;
   }

   public int getBodyVelState (double[] buf, int idx) {
      idx = myState.getBodyVel (buf, idx, new Twist());
      return idx;
   }

   public int getWorldVelState (double[] buf, int idx) {
      idx = myState.getVel (buf, idx);
      return idx;
   }

   public int setVelState (double[] buf, int idx) {
      if (dynamicVelInWorldCoords) {      
         idx = myState.setVel (buf, idx);
      }
      else {
         idx = myState.setBodyVel (buf, idx);
      }
      updateVelState();
      return idx;
   }

   public int setForce (double[] f, int idx) {
      myForce.f.x = f[idx++];
      myForce.f.y = f[idx++];
      myForce.f.z = f[idx++];
      myForce.m.x = f[idx++];
      myForce.m.y = f[idx++];
      myForce.m.z = f[idx++];
      return idx;
   }
 
   public int addForce (double[] f, int idx) {
      myForce.f.x += f[idx++];
      myForce.f.y += f[idx++];
      myForce.f.z += f[idx++];
      myForce.m.x += f[idx++];
      myForce.m.y += f[idx++];
      myForce.m.z += f[idx++];
      return idx;
   }
 
   public int getForce (double[] f, int idx) {
      f[idx++] = myForce.f.x;
      f[idx++] = myForce.f.y;
      f[idx++] = myForce.f.z;
      f[idx++] = myForce.m.x;
      f[idx++] = myForce.m.y;
      f[idx++] = myForce.m.z;
      return idx;
   }
 
   public Frame copy (
      int flags, Map<ModelComponent,ModelComponent> copyMap) {
      Frame comp = (Frame)super.copy (flags, copyMap);
      
      comp.initializeChildComponents();
      comp.setNavpanelDisplay (getNavpanelDisplay());

      comp.myState = new FrameState();
      comp.myForce = new Wrench();
      comp.myExternalForce = new Wrench();
      comp.myRenderFrame = new RigidTransform3d();
      comp.myAxisLength = myAxisLength;
      comp.myAxisDrawStyle = myAxisDrawStyle;
      comp.mySolveBlock = null;
      comp.mySolveBlockNum = -1;
      comp.mySolveBlockValidP = false;
      comp.setPose (getPose());
      return comp;
   }

   /**
    * Returns an array of all FrameMarkers currently associated with this
    * frame, including those contained in the {@code markers} list and those
    * external to the frame.
    * 
    * @return list of all frame markers
    */
   public FrameMarker[] getFrameMarkers() {
      LinkedList<FrameMarker> list = new LinkedList<FrameMarker>();
      if (myMasterAttachments != null) {
         for (DynamicAttachment a : myMasterAttachments) {
            if (a.getSlave() instanceof FrameMarker) {
               list.add ((FrameMarker)a.getSlave());
            }
         }
      }
      return list.toArray (new FrameMarker[0]);
   }

   public void setBodyVelocity (Twist v) {
      myState.setBodyVelocity (v);
      updateVelState();
   }

   public void getBodyVelocity (Twist v) {
      myState.getBodyVelocity (v);
   }

   /**
    * {@inheritDoc}
    */
   public String[] getTraceables() {
      return new String[] { "transforce", "moment" };
   }
   
   /**
    * {@inheritDoc}
    */
   public String getTraceablePositionProperty (String traceableName) {
      return "position";
   }

   public PointFrameAttachment createPointAttachment (Point pnt) {
      PointFrameAttachment pfa = new PointFrameAttachment (this, pnt, null);
      if (DynamicAttachmentWorker.containsLoop (pfa, pnt, null)) {
         throw new IllegalArgumentException (
            "attachment contains loop");
      }
      return pfa;
   }

   public FrameFrameAttachment createFrameAttachment (
      Frame frame, RigidTransform3d TFW) {
      if (frame == null && TFW == null) {
         throw new IllegalArgumentException (
            "frame and TFW cannot both be null");
      }
      if (frame != null && frame.isAttached()) {
         throw new IllegalArgumentException ("frame is already attached");
      }
      FrameFrameAttachment ffa = new FrameFrameAttachment (frame);
      ffa.set (this, TFW);
      if (frame != null) {
         if (DynamicAttachmentWorker.containsLoop (ffa, frame, null)) {
            throw new IllegalArgumentException (
               "attachment contains loop");
         }
      }
      return ffa;
   }

   public int getVelStateSize() {
      return 6;
   }

   public int getPosStateSize() {
      return 7;
   }

   /**
    * {@inheritDoc}
    */
   public boolean velocityLimitExceeded (double tlimit, double rlimit) {
      Twist vel = getVelocity();
      if (vel.containsNaN() ||
          vel.v.infinityNorm() > tlimit ||
          vel.w.infinityNorm() > rlimit) {
         return true;
      }
      else {
         return false;
      }
   }

   @Override
   public boolean isDuplicatable() {
      return false;
   }

   @Override
   public boolean getCopyReferences(List<ModelComponent> refs,
      ModelComponent ancestor) {
      return false;
   }

   public void setContactConstraint (
      double[] buf, double w, Vector3d dir, ContactPoint cpnt) {

      Point3d cpos = cpnt.getPosition();
      double lx = cpos.x - myState.pos.x;
      double ly = cpos.y - myState.pos.y;
      double lz = cpos.z - myState.pos.z;

      double nx = w*dir.x;
      double ny = w*dir.y;
      double nz = w*dir.z;

      buf[0] = nx;
      buf[1] = ny;
      buf[2] = nz;
      buf[3] = ly*nz - lz*ny;
      buf[4] = lz*nx - lx*nz;
      buf[5] = lx*ny - ly*nx;
   }

   public void addToPointVelocity (
      Vector3d vel, double w, ContactPoint cpnt) {
      
      // get point in world-oriented body coords
      Vector3d v = myState.vel.v;
      Vector3d o = myState.vel.w; // o for omega
      Point3d cpos = cpnt.getPosition();
      double lx = cpos.x - myState.pos.x;
      double ly = cpos.y - myState.pos.y;
      double lz = cpos.z - myState.pos.z;
      vel.x += w*(v.x - ly*o.z + lz*o.y);
      vel.y += w*(v.y - lz*o.x + lx*o.z);
      vel.z += w*(v.z - lx*o.y + ly*o.x);
   }

   /**
    * Called whenever the position state is changed. Subclasses
    * can use this as a hook to update anything that depends
    * on the position state.
    */
   protected void updatePosState() {
   }

   /**
    * Called whenever the velocity state is changed. Subclasses
    * can use this as a hook to update anything that depends
    * on the velocity state.
    */
   protected void updateVelState() {
   }

   /**
    * Update the state of any dynamic components which are attached to
    * this frame.
    */
   public void updateAttachmentPosStates() {
      if (myMasterAttachments != null) {
         for (DynamicAttachment a : myMasterAttachments) {
            a.updatePosStates();
         }
      }
   }  

   /**
    * Update the state of any non-dynamic components which are attached to this
    * frame.
    */
   protected void updateSlavePosStates() {
   }

   public void getState (DataBuffer data) {
      int dsize;
      if (MechSystemBase.mySaveForcesAsState) {
         dsize = getPosStateSize()+2*getVelStateSize();
      }
      else {
         dsize = getPosStateSize()+getVelStateSize();
      }
      int idx = data.dsize();
      data.dsetSize (idx+dsize);
      double[] dbuf = data.dbuffer();
      idx = getPosState (dbuf, idx);
      idx = getVelState (dbuf, idx);
      if (MechSystemBase.mySaveForcesAsState) {
         idx = getForce (dbuf, idx);
      }
   }

   public void setState (DataBuffer data) {
      int dsize;
      if (MechSystemBase.mySaveForcesAsState) {
         dsize = getPosStateSize()+2*getVelStateSize();
      }
      else {
         dsize = getPosStateSize()+getVelStateSize();
      }
      int idx = data.doffset();
      if (idx > data.dsize()-dsize) {
         throw new ArrayIndexOutOfBoundsException (
            "buffer does not have "+dsize+" doubles past the offset "+
            "(doff=" + data.doffset() + ", size=" + data.dsize() +")");
      }
      double[] dbuf = data.dbuffer();
      idx = setPosState (dbuf, idx);
      idx = setVelState (dbuf, idx);
      data.dskip (getPosStateSize()+getVelStateSize());
      if (MechSystemBase.mySaveForcesAsState) {
         idx = getForce (dbuf, idx);
         data.dskip (getVelStateSize());
      }
   }

   /**
    * {@inheritDoc}
    */
   public void setRandomPosState() {
      RigidTransform3d XFW = new RigidTransform3d();
      XFW.setRandom();
      setPose (XFW);
   }

   /**
    * {@inheritDoc}
    */
   public void setRandomVelState() {
      Twist vel = new Twist();
      vel.setRandom();
      setVelocity (vel);
   }

   /**
    * {@inheritDoc}
    */
   public void setRandomForce() {
      Wrench force = new Wrench();
      force.setRandom();
      setForce (force);
   }

   /* --- begin ContactMaster implementation --- */

   void addColumn (MatrixBlock blk, double[] col, int j, int nrows) {
      for (int i=0; i<nrows; i++) {
         blk.set (i, j, blk.get(i,j) + col[i]);
      }
   }

   public void add1DConstraintBlocks (
      SparseBlockMatrix GT, int bj, double scale, 
      ContactPoint cpnt, Vector3d dir) {
      int bi = getSolveIndex();
      if (bi != -1) {
         int nrows = getVelStateSize();
         MatrixBlock blk = GT.getBlock (bi, bj);
         if (blk == null) {
            blk = MatrixBlockBase.alloc (getVelStateSize(), 1);
            GT.addBlock (bi, bj, blk);
         }
         double[] buf = new double[nrows];
         // Compute block column in buf and add it to the block.
         // Expand special cases for efficiency:
         setContactConstraint (buf, scale, dir, cpnt);
         if (nrows == 6) {
            Matrix6x1Block cblk = (Matrix6x1Block)blk;
            cblk.m00 += buf[0];
            cblk.m10 += buf[1];
            cblk.m20 += buf[2];
            cblk.m30 += buf[3];
            cblk.m40 += buf[4];
            cblk.m50 += buf[5];
         }
         else {
            addColumn (blk, buf, 0, nrows);
         }
      }
   }

   public void add2DConstraintBlocks (
      SparseBlockMatrix GT, int bj, double scale,
      ContactPoint cpnt, Vector3d dir0, Vector3d dir1) {
      int bi = getSolveIndex();
      if (bi != -1) {
         int nrows = getVelStateSize();
         MatrixBlock blk = GT.getBlock (bi, bj);
         if (blk == null) {
            blk = MatrixBlockBase.alloc (nrows, 2);
            GT.addBlock (bi, bj, blk);
         }
         double[] buf = new double[nrows];
         // Compute first block column in buf and add it to the block.
         // Expand special cases for efficiency:
         setContactConstraint (buf, scale, dir0, cpnt);
         if (nrows == 6) {
            Matrix6x2Block cblk = (Matrix6x2Block)blk;
            cblk.m00 += buf[0];
            cblk.m10 += buf[1];
            cblk.m20 += buf[2];
            cblk.m30 += buf[3];
            cblk.m40 += buf[4];
            cblk.m50 += buf[5];
         }
         else {
            addColumn (blk, buf, 0, nrows);
         }
         // Compute second block column in buf and add it to the block.
         // Expand special cases for efficiency:
         setContactConstraint (buf, scale, dir1, cpnt);
         if (nrows == 6) {
            Matrix6x2Block cblk = (Matrix6x2Block)blk;
            cblk.m01 += buf[0];
            cblk.m11 += buf[1];
            cblk.m21 += buf[2];
            cblk.m31 += buf[3];
            cblk.m41 += buf[4];
            cblk.m51 += buf[5];
         }
         else {
            addColumn (blk, buf, 1, nrows);
         }
      }
   }
   
   public void addRelativeVelocity (
      Vector3d vel, double scale, ContactPoint cpnt) {
      addToPointVelocity (vel, scale, cpnt);
   }

   public void computeForceOnMasters (
      VectorNd uvec, Vector3d fc, double scale, ContactPoint cpnt,
      SparseBlockMatrix S) {
      int si;
      if ((si=getSolveIndex()) != -1) {
         Wrench wr = new Wrench(); // force to add
         Point3d locw = new Point3d(); // point location in world
         locw.sub (cpnt.getPosition(), getPosition());
         wr.f.set (fc);
         wr.m.cross (locw, fc);
         uvec.addScaledSubVector (S.getBlockRowOffset(si), scale, wr);
      }
   }
   // isControllable already defined

   public int collectMasterComponents (
      HashSet<DynamicComponent> masters, boolean activeOnly) {

      if (!activeOnly || isActive()) {
         if (masters.add (this)) {
            return 1;
         }
      }
      return 0;
   }

   /* --- I/O methods --- */

   public void scan (ReaderTokenizer rtok, Object ref) throws IOException {
      myComponents.scanBegin();
      myState.vel.setZero();
      super.scan (rtok, ref);
   }

   protected boolean scanItem (ReaderTokenizer rtok, Deque<ScanToken> tokens)
      throws IOException {

      rtok.nextToken();
      if (myComponents.scanAndStoreComponentByName (rtok, tokens)) {
         return true;
      }
      else if (scanAttributeName (rtok, "pose")) {
         RigidTransform3d X = new RigidTransform3d();
         X.scan (rtok);
         myState.setPose (X);
         return true;
      }
      else if (scanAttributeName (rtok, "position")) {
         Point3d pos = new Point3d();
         pos.scan (rtok);
         setPosition (pos);
         return true;
      }
      else if (scanAttributeName (rtok, "rotation")) {
         Quaternion q = new Quaternion();
         q.scan (rtok);
         setRotation (q);
         return true;
      }
      else if (scanAttributeName (rtok, "vel")) {
         rtok.scanToken ('[');
         myState.vel.scan (rtok);
         rtok.scanToken (']');
         return true;
      }
      rtok.pushBack();
      return super.scanItem (rtok, tokens);
   }

   protected boolean postscanItem (
      Deque<ScanToken> tokens, CompositeComponent ancestor) 
         throws IOException {

      if (myComponents.postscanComponent (tokens, ancestor)) {
         return true;
      }
      return super.postscanItem (tokens, ancestor);
   }

   @Override
   public void postscan (
      Deque<ScanToken> tokens, CompositeComponent ancestor) throws IOException {
      super.postscan (tokens, ancestor);
      setScanning (true); // set true again after super.postscan() set to false
      myComponents.scanEnd();
      updatePosState();
      setScanning (false);
   }

   protected void writeItems (
      PrintWriter pw, NumberFormat fmt, CompositeComponent ancestor)
      throws IOException {
      getAllPropertyInfo().writeNonDefaultProps (this, pw, fmt, ancestor);
      pw.println ("position=[ " + myState.getPosition().toString (fmt) + "]");
      pw.println ("rotation=[ " + myState.getRotation().toString (fmt) + "]");
      // pw.println ("pose=" + myState.XFrameToWorld.toString (
      //    fmt, RigidTransform3d.AXIS_ANGLE_STRING));
      if (!myState.vel.v.equals (zeroVect) || !myState.vel.w.equals (zeroVect)) {
         pw.print ("vel=[ ");
         pw.print (myState.vel.toString (fmt));
         pw.println (" ]");
      }
      myComponents.writeComponentsByName (pw, fmt, ancestor);
   }

   /* ==== CompositeComponent implementation ==== */

   public void updateNameMap (
      String newName, String oldName, ModelComponent comp) {
      myComponents.updateNameMap (newName, oldName, comp);
   }

   /**
    * {@inheritDoc}
    */
   public ModelComponent findComponent (String path) {
      return ComponentUtils.findComponent (this, path);
   }

   /**
    * {@inheritDoc}
    */
   public ModelComponent get (String nameOrNumber) {
      return myComponents.get (nameOrNumber);
   }

   /**
    * {@inheritDoc}
    */
   public ModelComponent get (int idx) {
      return myComponents.get (idx);
   }

   /**
    * {@inheritDoc}
    */
   public ModelComponent getByNumber (int num) {
      return myComponents.getByNumber (num);
   }

   /**
    * {@inheritDoc}
    */
   public int getNumberLimit() {
      return myComponents.getNumberLimit();
   }

   /**
    * {@inheritDoc}
    */
   public int indexOf (ModelComponent comp) {
      return myComponents.indexOf (comp);
   }

   /**
    * {@inheritDoc}
    */
   public int numComponents() {
      return myComponents.size();
   }

   /**
    * {@inheritDoc}
    */
   public void componentChanged (ComponentChangeEvent e) {
      myComponents.componentChanged (e);
      notifyParentOfChange (e);
   }

   /**
    * {@inheritDoc}
    */
   public NavpanelDisplay getNavpanelDisplay() {
      return myDisplayMode;
   }

   /**
    * {@inheritDoc}
    */
   public boolean hierarchyContainsReferences() {
      return false;
   }

   /* ==== marker support === */

   public FrameMarker createMarker(Point3d pnt) {
      FrameMarker marker = new FrameMarker();
      marker.setFrame (this);
      marker.setWorldLocation (pnt);
      return marker;
   }
   
   public boolean canAddMarker (Marker mkr) {
      if (mkr instanceof FrameMarker) {
         return true;
      }
      return false;
   }

   /**
    * Returns the list of FrameMarkers associated with this frame.
    * 
    * @return frame marker list
    */
   public PointList<? extends FrameMarker> getMarkers() {
      return myMarkers;
   }
   
   public boolean addMarker (Marker mkr) {
      if (mkr instanceof FrameMarker) {
         addMarker ((FrameMarker)mkr);
         return true;
      }
      return false;
   }
      
   /**
    * Adds a FrameMarker to this Frame's {@code markers} list.
    * The marker's frame will be set to this frame.
    * 
    * @param mkr marker to add
    */
   public void addMarker (FrameMarker mkr) {
      if (mkr.getFrame() != this) {
         mkr.setFrame (this);
      }
      myMarkers.add (mkr);
   }
   
   /**
    * Creates a FrameMarker attached to this frame and adds it to the frame's
    * {@code markers} list. The marker's position in world coordinates is 
    * given by {@code pos}.
    * 
    * @param pos initial position of the marker in world coordinates
    * @return created marker
    */
   public FrameMarker addMarkerWorld (Point3d pos) {
      FrameMarker mkr = new FrameMarker ();
      mkr.setFrame (this);
      mkr.setWorldLocation (pos);
      myMarkers.add (mkr);
      return mkr;
   }
   
   /**
    * Creates a FrameMarker attached to this frame and adds it to the frame's
    * {@code markers} list. The markers location relative to the frame is 
    * given by [@code loc}.
    * 
    * @param loc location of the marker relative to this frame
    * @return created marker
    */
   public FrameMarker addMarker (Point3d loc) {
      FrameMarker mkr = new FrameMarker ();
      mkr.setFrame (this);
      mkr.setLocation (loc);
      myMarkers.add (mkr);
      return mkr;
   }
   
   /**
    * Creates a FrameMarker attached to this frame and adds it to the frame's
    * {@code markers} list. If the frame is an instance of {@link 
    * HasSurfaceMesh}, the marker's position is determined the nearest
    * intersection of the specified ray and the mesh, with {@code null} being 
    * returned if there is no intersection. Otherwise, the marker's position is
    * set to the frame's origin.
    * 
    * @param ray to line intersect with the frame's surface mesh to determine
    * the marker location
    * @return created marker, or {@code null} if there is no mesh-ray
    * intersection
    */
   public Marker createMarker (Line ray) { 
      Point3d pos = null;
      FrameMarker mkr = null;
      if (this instanceof HasSurfaceMesh) {
         Point3d isect = new Point3d();
         if (((HasSurfaceMesh)this).computeRayIntersection (isect, ray)) {
            pos = isect;
         }
      }
      else {
         pos = new Point3d(getPose().p);
      } 
      if (pos != null) {
         mkr = new FrameMarker();
         mkr.setFrame (this);
         mkr.setWorldLocation (pos);
      }
      return mkr;
   }
   
   public boolean removeMarker (FrameMarker mkr) {
      return myMarkers.remove (mkr);
   }
   
   public void clearMarkers() {
      myMarkers.removeAll();
   }
   
//   /**
//    * Returns the FrameMarkers associated with this frame.
//    *
//    * @return frame's marker list
//    */
//   public PointList<FrameMarker> getMarkers () {
//      return myMarkers;
//   }

   /* ==== attached frame support ==== */

   /**
    * Returns the list of FrameAttachedFrames associated with this frame.
    *
    * @return attached frame list
    */
   public RenderableComponentList<FrameAttachedFrame> getAttachedFrames() {
      return myAttachedFrames;
   }

   /**
    * Adds a FrameAttachedFrame to this Frame's {@code attachedFrames} list.
    * The attached frame's master frame will be set to this frame.
    *
    * @param frm attached frame to add
    */
   public void addAttachedFrame (FrameAttachedFrame frm) {
      if (frm.getFrame() != this) {
         frm.setFrame (this);
      }
      myAttachedFrames.add (frm);
   }

   /**
    * Creates a FrameAttachedFrame attached to this frame and adds it to the
    * frame's {@code attachedFrames} list. The attached frame's pose in world
    * coordinates is given by {@code TFW}.
    *
    * @param TFW initial pose of the attached frame in world coordinates
    * @return created attached frame
    */
   public FrameAttachedFrame addAttachedFrameWorld (RigidTransform3d TFW) {
      FrameAttachedFrame frm = new FrameAttachedFrame();
      frm.setPose (TFW);
      frm.setFrame (this);
      myAttachedFrames.add (frm);
      return frm;
   }

   /**
    * Creates a FrameAttachedFrame attached to this frame and adds it to the
    * frame's {@code attachedFrames} list. The attached frame's pose relative
    * to this frame is given by {@code TFM}.
    *
    * @param TFM transform from the attached frame to this frame
    * @return created attached frame
    */
   public FrameAttachedFrame addAttachedFrame (RigidTransform3d TFM) {
      FrameAttachedFrame frm = new FrameAttachedFrame();
      frm.setFrame (this);
      frm.setTFM (TFM);
      myAttachedFrames.add (frm);
      return frm;
   }

   /**
    * Removes a FrameAttachedFrame from this Frame's {@code attachedFrames}
    * list.
    *
    * @param frm attached frame to remove
    * @return {@code true} if the frame was present and removed
    */
   public boolean removeAttachedFrame (FrameAttachedFrame frm) {
      return myAttachedFrames.remove (frm);
   }

   /**
    * Removes all FrameAttachedFrames from this Frame's {@code attachedFrames}
    * list.
    */
   public void clearAttachedFrames() {
      myAttachedFrames.removeAll();
   }

   /* ==== composite component support ==== */

   public void add (ModelComponent comp) {
      myComponents.add (comp);
   }

   public boolean remove (ModelComponent comp) {
      return myComponents.remove (comp);
   }

   protected void notifyStructureChanged (Object comp) {
      notifyStructureChanged (comp, /*stateIsChanged=*/true);
   }

   protected void notifyStructureChanged (Object comp, boolean stateIsChanged) {
      if (comp instanceof CompositeComponent) {
         notifyParentOfChange (
            new StructureChangeEvent ((CompositeComponent)comp,stateIsChanged));
      }
      else if (!stateIsChanged) {
         notifyParentOfChange (
            StructureChangeEvent.defaultStateNotChangedEvent);
      }
      else {
         notifyParentOfChange (
            StructureChangeEvent.defaultEvent);
      }
   }

   /**
    * Sets the display mode for this component. This controls
    * how the component is displayed in a navigation panel. The default
    * setting is <code>NORMAL</code>.
    *
    * @param mode new display mode
    */
   public void setNavpanelDisplay (NavpanelDisplay mode) {
      myDisplayMode = mode;
   }

   /* ==== Overrides of HierarchyNode to expose children ==== */

   public Iterator<? extends HierarchyNode> getChildren() {
      return myComponents.iterator();
   }

   public boolean hasChildren() {
      // hasChildren() might be called in the super() constructor, from the
      // property progagation code, before myComponents has been instantiated
      return myComponents != null && myComponents.size() > 0;
   }

}
