/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import artisynth.core.modelbase.ComponentUtils;
import artisynth.core.modelbase.CompositeComponent;
import artisynth.core.modelbase.ModelComponent;
import artisynth.core.modelbase.ModelComponentBase;
import artisynth.core.modelbase.ScanWriteUtils;
import artisynth.core.util.ScalableUnits;
import artisynth.core.util.ScanToken;
import maspack.matrix.Matrix;
import maspack.matrix.Matrix3d;
import maspack.matrix.Matrix3x6Block;
import maspack.matrix.Matrix6x3Block;
import maspack.matrix.MatrixBlock;
import maspack.matrix.MatrixNd;
import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.SparseNumberedBlockMatrix;
import maspack.matrix.Vector3d;
import maspack.properties.PropertyList;
import maspack.spatialmotion.Twist;
import maspack.spatialmotion.Wrench;
import maspack.util.ListRemove;
import maspack.util.NumberFormat;
import maspack.util.ReaderTokenizer;

/**
 * Applies forces to one or more points to confine them within, or exclude
 * them from, a {@link ConfinementRegion}. For each point, the force is
 * determined from the displacement {@code u = q - c}, where {@code q} is the
 * point's position and {@code c} is the nearest point on the region
 * boundary, according to
 * <pre>
 * f = -K |u|^(n-1) u - D (v . n) n
 * </pre>
 * where {@code K} is the stiffness, {@code n >= 1} is the exponent, {@code
 * D} is the damping, {@code n} is the unit vector along {@code u}, and
 * {@code v} is the velocity of the point relative to the region frame. A
 * value of {@code n = 1} gives a linear force. Whether the force is active
 * depends on the {@code side} property (see {@link Side}). An equal and
 * opposite force is applied to the region's frame, so that if the region is
 * attached to another body (e.g., using {@link MechModel#attachFrame}), the
 * reaction is transmitted to that body.
 *
 * <p>Forces may change discontinuously as a point crosses surfaces on which
 * the nearest boundary point is not unique, which occur for non-convex
 * regions, and inside convex regions when the side is {@link Side#OUTSIDE} or
 * {@link Side#SURFACE}.
 */
public class PointRegionForce extends ModelComponentBase
   implements ForceComponent, ScalableUnits {

   /**
    * Determines where the points are to be kept, and hence when the force is
    * active.
    */
   public enum Side {
      /**
       * Points are kept inside the region; force is active only when outside.
       */
      INSIDE,

      /**
       * Points are kept outside the region; force is active only when inside.
       */
      OUTSIDE,

      /**
       * Points are kept on the region boundary; force is active everywhere.
       */
      SURFACE
   };

   /**
    * If {@code true}, the position Jacobian is symmetrized by removing the
    * asymmetric part of its rotational term.
    */
   public static boolean mySymmetricJacobian = true;

   protected ConfinementRegion myRegion;
   protected ArrayList<Point> myPoints = new ArrayList<>();

   public static double DEFAULT_STIFFNESS = 1.0;
   protected double myStiffness = DEFAULT_STIFFNESS;

   public static double DEFAULT_DAMPING = 0.0;
   protected double myDamping = DEFAULT_DAMPING;

   public static double DEFAULT_EXPONENT = 1.0;
   protected double myExponent = DEFAULT_EXPONENT;

   public static Side DEFAULT_SIDE = Side.INSIDE;
   protected Side mySide = DEFAULT_SIDE;

   public static boolean DEFAULT_ENABLED = true;
   protected boolean myEnabledP = DEFAULT_ENABLED;

   public static PropertyList myProps =
      new PropertyList (PointRegionForce.class, ModelComponentBase.class);

   static {
      myProps.add ("stiffness", "force stiffness constant", DEFAULT_STIFFNESS);
      myProps.add (
         "damping", "damping along the force direction", DEFAULT_DAMPING);
      myProps.add (
         "exponent", "exponent of the force law", DEFAULT_EXPONENT, "[1,inf]");
      myProps.add (
         "side", "where the points are to be kept", DEFAULT_SIDE);
      myProps.add ("enabled", "enables/disables forces", DEFAULT_ENABLED);
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   public PointRegionForce () {
   }

   /**
    * Creates an unnamed force for a specified region, with no points.
    *
    * @param region region to confine points with respect to
    */
   public PointRegionForce (ConfinementRegion region) {
      this ((String)null, region);
   }

   /**
    * Creates an unnamed force for a specified point and region.
    *
    * @param pnt point to be confined
    * @param region region to confine the point with respect to
    */
   public PointRegionForce (Point pnt, ConfinementRegion region) {
      this ((String)null, pnt, region);
   }

   /**
    * Creates a force for a specified region, with no points.
    *
    * @param name name of the force component
    * @param region region to confine points with respect to
    */
   public PointRegionForce (String name, ConfinementRegion region) {
      this();
      setName (name);
      setRegion (region);
   }

   /**
    * Creates a force for a specified point and region.
    *
    * @param name name of the force component
    * @param pnt point to be confined
    * @param region region to confine the point with respect to
    */
   public PointRegionForce (
      String name, Point pnt, ConfinementRegion region) {
      this (name, region);
      addPoint (pnt);
   }

   // ----- properties and accessors -----

   public ConfinementRegion getRegion() {
      return myRegion;
   }

   public void setRegion (ConfinementRegion region) {
      myRegion = region;
   }

   /**
    * Adds a point to this force.
    *
    * @param pnt point to add
    */
   public void addPoint (Point pnt) {
      myPoints.add (pnt);
   }

   /**
    * Removes a point from this force.
    *
    * @param pnt point to remove
    * @return {@code true} if the point was present
    */
   public boolean removePoint (Point pnt) {
      return myPoints.remove (pnt);
   }

   /**
    * Removes all points from this force.
    */
   public void clearAllPoints() {
      myPoints.clear();
   }

   public int numPoints() {
      return myPoints.size();
   }

   public Point getPoint (int idx) {
      return myPoints.get (idx);
   }

   /**
    * Returns a list of the points associated with this force.
    *
    * @return list of points (copy)
    */
   public ArrayList<Point> getPoints() {
      return new ArrayList<>(myPoints);
   }

   public double getStiffness() {
      return myStiffness;
   }

   public void setStiffness (double k) {
      myStiffness = k;
   }

   public double getDamping() {
      return myDamping;
   }

   public void setDamping (double d) {
      myDamping = d;
   }

   public double getExponent() {
      return myExponent;
   }

   /**
    * Sets the exponent of the force law, which must be {@code >= 1}.
    *
    * @param n force law exponent
    */
   public void setExponent (double n) {
      if (n < 1) {
         throw new IllegalArgumentException (
            "exponent is "+n+"; must be >= 1");
      }
      myExponent = n;
   }

   public Side getSide() {
      return mySide;
   }

   /**
    * Sets where points are to be kept relative to the region, which
    * determines when the force is active. See {@link Side}.
    *
    * @param side where points are to be kept
    */
   public void setSide (Side side) {
      mySide = side;
   }

   public boolean getEnabled() {
      return myEnabledP;
   }

   public void setEnabled (boolean enabled) {
      myEnabledP = enabled;
   }

   // ----- force computation -----

   /**
    * Returns {@code true} if the force is active for a point whose signed
    * distance from the region boundary is {@code d}.
    */
   protected boolean isActive (double d) {
      if (Double.isInfinite (d)) {
         return false;
      }
      switch (mySide) {
         case INSIDE: return d > 0;
         case OUTSIDE: return d < 0;
         case SURFACE: return d != 0;
         default: return false;
      }
   }

   /**
    * Computes the elastic (non-damping) force acting on a point. Returns
    * {@code false} if the force is not active, in which case the outputs are
    * undefined.
    *
    * @param f returns the force on the point (world coordinates)
    * @param Gw if not {@code null}, returns the derivative of {@code f} with
    * respect to the point position, for a fixed region frame
    * @param nrm returns the unit force direction (world coordinates)
    * @param r returns the point position relative to the region frame
    * origin (world coordinates)
    * @param pos point position (world coordinates)
    * @return {@code true} if the force is active
    */
   protected boolean computeElasticForce (
      Vector3d f, Matrix3d Gw, Vector3d nrm, Vector3d r, Point3d pos) {

      RigidTransform3d TRW = myRegion.getPose();
      r.sub (pos, TRW.p);
      Point3d q = new Point3d();
      q.inverseTransform (TRW.R, r);
      Point3d c = new Point3d();
      Matrix3d dcdq = (Gw != null ? new Matrix3d() : null);
      double d = myRegion.nearestBoundaryPoint (c, dcdq, q);
      if (!isActive (d)) {
         return false;
      }
      Vector3d u = new Vector3d();
      u.sub (q, c);
      double m = u.norm();
      if (m == 0) {
         return false;
      }
      nrm.scale (1/m, u);
      double e = myExponent;
      double g = myStiffness*(e == 1 ? 1 : Math.pow (m, e-1));
      f.scale (-g, u);
      if (Gw != null) {
         // G = -g (I + (e-1) n n^T) (I - dcdq)
         Matrix3d dudq = new Matrix3d();
         dudq.setIdentity();
         dudq.sub (dcdq);
         Matrix3d A = new Matrix3d();
         A.setIdentity();
         A.addScaledOuterProduct (e-1, nrm, nrm);
         Gw.mul (A, dudq);
         Gw.scale (-g);
         Gw.transform (TRW.R);
      }
      f.transform (TRW.R);
      nrm.transform (TRW.R);
      return true;
   }

   /**
    * Computes the total force acting on a point, including damping, along
    * with the reaction wrench on the region frame. Returns {@code false} if
    * the force is not active.
    *
    * @param f returns the force on the point
    * @param wr returns the wrench on the region frame (world coordinates,
    * with the moment about the frame origin)
    * @param pnt point to compute the force for
    * @return {@code true} if the force is active
    */
   protected boolean computeForces (Vector3d f, Wrench wr, Point pnt) {
      Vector3d nrm = new Vector3d();
      Vector3d r = new Vector3d();
      if (!computeElasticForce (f, null, nrm, r, pnt.getPosition())) {
         return false;
      }
      if (myDamping != 0) {
         // velocity of the point relative to the region frame
         Twist tw = myRegion.getVelocity();
         Vector3d vrel = new Vector3d();
         vrel.cross (tw.w, r);
         vrel.add (tw.v);
         vrel.sub (pnt.getVelocity(), vrel);
         f.scaledAdd (-myDamping*nrm.dot(vrel), nrm);
      }
      wr.f.negate (f);
      wr.m.cross (f, r);
      return true;
   }

   /**
    * {@inheritDoc}
    */
   public void applyForces (double t) {
      if (!myEnabledP || myRegion == null) {
         return;
      }
      Vector3d f = new Vector3d();
      Wrench wr = new Wrench();
      for (Point pnt : myPoints) {
         if (computeForces (f, wr, pnt)) {
            pnt.addForce (f);
            myRegion.addForce (wr);
         }
      }
   }

   /**
    * Sets {@code S} to the cross product matrix of {@code v}.
    */
   private static void setSkew (Matrix3d S, Vector3d v) {
      S.setZero();
      S.m01 = -v.z; S.m02 =  v.y;
      S.m10 =  v.z; S.m12 = -v.x;
      S.m20 = -v.y; S.m21 =  v.x;
   }

   /**
    * Computes the 9 x 9 position Jacobian for a point, with rows giving the
    * point force, region frame force and region frame moment, and columns
    * giving the point position, region frame position and region frame
    * rotation (all in world coordinates). Returns {@code false} if the force
    * is not active.
    *
    * @param K returns the Jacobian
    * @param pnt point to compute the Jacobian for
    * @return {@code true} if the force is active
    */
   protected boolean computePosJacobian (MatrixNd K, Point pnt) {
      Vector3d f = new Vector3d();
      Matrix3d Gw = new Matrix3d();
      Vector3d nrm = new Vector3d();
      Vector3d r = new Vector3d();
      if (!computeElasticForce (f, Gw, nrm, r, pnt.getPosition())) {
         return false;
      }
      // f depends on q = R^T (x - p), so that
      // df = Gw (dx - dp + [r] dth) - [f] dth
      Matrix3d Sr = new Matrix3d();
      Matrix3d Sf = new Matrix3d();
      setSkew (Sr, r);
      setSkew (Sf, f);
      Matrix3d B = new Matrix3d();
      B.mul (Gw, Sr);
      B.sub (Sf);           // B = df/dth = Gw [r] - [f]
      Matrix3d C = new Matrix3d();
      C.mul (Sr, Gw);
      C.sub (Sf, C);        // C = dm/dx = [f] - [r] Gw
      Matrix3d E = new Matrix3d();
      E.mul (Sr, B);
      E.negate();           // E = dm/dth = -[r] Gw [r] + [r][f]
      if (mySymmetricJacobian) {
         // replace [r][f] with its symmetric part
         Matrix3d T = new Matrix3d();
         T.mul (Sr, Sf);
         Matrix3d TT = new Matrix3d();
         TT.transpose (T);
         T.sub (TT);
         E.scaledAdd (-0.5, T);
      }
      Matrix3d Gn = new Matrix3d();
      Gn.negate (Gw);
      Matrix3d Bn = new Matrix3d();
      Bn.negate (B);
      Matrix3d Cn = new Matrix3d();
      Cn.negate (C);
      K.setSize (9, 9);
      K.setSubMatrix (0, 0, Gw);
      K.setSubMatrix (0, 3, Gn);
      K.setSubMatrix (0, 6, B);
      K.setSubMatrix (3, 0, Gn);
      K.setSubMatrix (3, 3, Gw);
      K.setSubMatrix (3, 6, Bn);
      K.setSubMatrix (6, 0, C);
      K.setSubMatrix (6, 3, Cn);
      K.setSubMatrix (6, 6, E);
      return true;
   }

   /**
    * Computes the 9 x 9 velocity Jacobian for a point, arranged as for
    * {@link #computePosJacobian}, with the rotation column replaced by the
    * angular velocity. Returns {@code false} if the force is not active or
    * there is no damping.
    *
    * @param K returns the Jacobian
    * @param pnt point to compute the Jacobian for
    * @return {@code true} if the force is active and there is damping
    */
   protected boolean computeVelJacobian (MatrixNd K, Point pnt) {
      if (myDamping == 0) {
         return false;
      }
      Vector3d f = new Vector3d();
      Vector3d nrm = new Vector3d();
      Vector3d r = new Vector3d();
      if (!computeElasticForce (f, null, nrm, r, pnt.getPosition())) {
         return false;
      }
      // f = -N (vx - vp + [r] w), where N = D n n^T
      Matrix3d N = new Matrix3d();
      N.outerProduct (nrm, nrm);
      N.scale (myDamping);
      Matrix3d Sr = new Matrix3d();
      setSkew (Sr, r);
      Matrix3d NS = new Matrix3d();
      NS.mul (N, Sr);       // N [r]
      Matrix3d SN = new Matrix3d();
      SN.mul (Sr, N);       // [r] N
      Matrix3d SNS = new Matrix3d();
      SNS.mul (SN, Sr);     // [r] N [r]
      Matrix3d Nn = new Matrix3d();
      Nn.negate (N);
      Matrix3d NSn = new Matrix3d();
      NSn.negate (NS);
      Matrix3d SNn = new Matrix3d();
      SNn.negate (SN);
      K.setSize (9, 9);
      K.setSubMatrix (0, 0, Nn);
      K.setSubMatrix (0, 3, N);
      K.setSubMatrix (0, 6, NSn);
      K.setSubMatrix (3, 0, N);
      K.setSubMatrix (3, 3, Nn);
      K.setSubMatrix (3, 6, NS);
      K.setSubMatrix (6, 0, SN);
      K.setSubMatrix (6, 3, SNn);
      K.setSubMatrix (6, 6, SNS);
      return true;
   }

   /**
    * Adds {@code s} times the submatrix of {@code K} at {@code (i0, j0)} to
    * the block {@code blk}.
    */
   private static void addToBlock (
      MatrixBlock blk, MatrixNd K, int i0, int j0, double s) {
      for (int i=0; i<blk.rowSize(); i++) {
         for (int j=0; j<blk.colSize(); j++) {
            blk.set (i, j, blk.get(i, j) + s*K.get(i0+i, j0+j));
         }
      }
   }

   /**
    * Adds {@code s} times a 9 x 9 point Jacobian to the solve matrix.
    */
   private void addJacobian (
      SparseNumberedBlockMatrix M, MatrixNd K, int bp, int bf, double s) {
      if (bp != -1) {
         addToBlock (M.getBlock (bp, bp), K, 0, 0, s);
      }
      if (bf != -1) {
         addToBlock (M.getBlock (bf, bf), K, 3, 3, s);
      }
      if (bp != -1 && bf != -1) {
         addToBlock (M.getBlock (bp, bf), K, 0, 3, s);
         addToBlock (M.getBlock (bf, bp), K, 3, 0, s);
      }
   }

   /**
    * {@inheritDoc}
    */
   public void addSolveBlocks (SparseNumberedBlockMatrix M) {
      if (myRegion == null) {
         return;
      }
      myRegion.setActiveJacobian (true);
      for (Point pnt : myPoints) {
         pnt.setActiveJacobian (true);
      }
      int bf = myRegion.getSolveIndex();
      if (bf == -1) {
         return;
      }
      for (Point pnt : myPoints) {
         int bp = pnt.getSolveIndex();
         if (bp != -1) {
            if (M.getBlock (bp, bf) == null) {
               M.addBlock (bp, bf, new Matrix3x6Block());
            }
            if (M.getBlock (bf, bp) == null) {
               M.addBlock (bf, bp, new Matrix6x3Block());
            }
         }
      }
   }

   /**
    * {@inheritDoc}
    */
   public void addPosJacobian (SparseNumberedBlockMatrix M, double s) {
      if (!myEnabledP || myRegion == null) {
         return;
      }
      int bf = myRegion.getSolveIndex();
      MatrixNd K = new MatrixNd (9, 9);
      for (Point pnt : myPoints) {
         if (computePosJacobian (K, pnt)) {
            addJacobian (M, K, pnt.getSolveIndex(), bf, s);
         }
      }
   }

   /**
    * {@inheritDoc}
    */
   public void addVelJacobian (SparseNumberedBlockMatrix M, double s) {
      if (!myEnabledP || myRegion == null) {
         return;
      }
      int bf = myRegion.getSolveIndex();
      MatrixNd K = new MatrixNd (9, 9);
      for (Point pnt : myPoints) {
         if (computeVelJacobian (K, pnt)) {
            addJacobian (M, K, pnt.getSolveIndex(), bf, s);
         }
      }
   }

   /**
    * {@inheritDoc}
    */
   public int getJacobianType() {
      if (!myEnabledP) {
         return Matrix.SPD;
      }
      else if (mySymmetricJacobian) {
         return Matrix.SYMMETRIC;
      }
      else {
         return 0;
      }
   }

   // ----- scaling -----

   public void scaleDistance (double s) {
      // force scales by s and displacement^n by s^n
      myStiffness *= Math.pow (s, 1-myExponent);
   }

   public void scaleMass (double s) {
      myStiffness *= s;
      myDamping *= s;
   }

   // ----- references and I/O -----

   @Override
   public void getHardReferences (List<ModelComponent> refs) {
      super.getHardReferences (refs);
      if (myRegion != null) {
         refs.add (myRegion);
      }
   }

   @Override
   public void getSoftReferences (List<ModelComponent> refs) {
      super.getSoftReferences (refs);
      refs.addAll (myPoints);
   }

   @SuppressWarnings("unchecked")
   @Override
   public void updateReferences (boolean undo, Deque<Object> undoInfo) {
      super.updateReferences (undo, undoInfo);
      if (undo) {
         Object obj = undoInfo.removeFirst();
         if (obj != NULL_OBJ) {
            ((ListRemove<Point>)obj).undo();
         }
      }
      else {
         // remove points which are no longer in the hierarchy
         ListRemove<Point> pointRemove = null;
         for (int i=0; i<myPoints.size(); i++) {
            if (!ComponentUtils.areConnected (this, myPoints.get(i))) {
               if (pointRemove == null) {
                  pointRemove = new ListRemove<Point>(myPoints);
               }
               pointRemove.requestRemove (i);
            }
         }
         if (pointRemove != null) {
            pointRemove.remove();
            undoInfo.addLast (pointRemove);
         }
         else {
            undoInfo.addLast (NULL_OBJ);
         }
      }
   }

   protected boolean scanItem (ReaderTokenizer rtok, Deque<ScanToken> tokens)
      throws IOException {

      rtok.nextToken();
      if (scanAndStoreReference (rtok, "region", tokens)) {
         return true;
      }
      else if (ScanWriteUtils.scanAndStoreReferences (
                  rtok, "points", tokens) >= 0) {
         return true;
      }
      rtok.pushBack();
      return super.scanItem (rtok, tokens);
   }

   protected boolean postscanItem (
      Deque<ScanToken> tokens, CompositeComponent ancestor) throws IOException {

      if (postscanAttributeName (tokens, "region")) {
         myRegion = postscanReference (
            tokens, ConfinementRegion.class, ancestor);
         return true;
      }
      else if (postscanAttributeName (tokens, "points")) {
         myPoints.clear();
         ScanWriteUtils.postscanReferences (
            tokens, myPoints, Point.class, ancestor);
         return true;
      }
      return super.postscanItem (tokens, ancestor);
   }

   protected void writeItems (
      PrintWriter pw, NumberFormat fmt, CompositeComponent ancestor)
      throws IOException {

      super.writeItems (pw, fmt, ancestor);
      if (myRegion != null) {
         pw.println (
            "region="+ComponentUtils.getWritePathName (ancestor, myRegion));
      }
      pw.print ("points=");
      ScanWriteUtils.writeBracketedReferences (pw, myPoints, ancestor);
   }
}
