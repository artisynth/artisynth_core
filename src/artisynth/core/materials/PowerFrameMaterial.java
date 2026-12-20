package artisynth.core.materials;

import maspack.matrix.Matrix3d;
import maspack.matrix.Matrix6d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.RotationMatrix3d;
import maspack.matrix.Vector3d;
import maspack.matrix.Vector3i;
import maspack.util.*;
import maspack.properties.PropertyList;
import maspack.spatialmotion.Twist;
import maspack.spatialmotion.Wrench;

/**
 * A FrameMaterial that computes restoring forces along the translational and
 * rotational directions according to a power law of the form
 * <pre>
 * f = K sgn(d) |d|^n
 * </pre>
 * where K is a stiffness, d is a displacement, and n is an exponent.  A value
 * of n = 1 results in a standard linear relationship {@code f = K d}.
 *
 * <p> Stiffnesses and exponents can be specified for each of the six
 * translational and rotational directions. Rotational displacements, and the
 * resulting forces, are computed with respect to the x-y-z rotation angles of
 * the rotational displacement matrix, as computed using {@link
 * RotationMatrix3d#getXyz}. For both translational and rotational
 * displacements, it is possible to specify a deadband {@code b}, such that the
 * displacement {@code d} applied to the force law is determined from the true
 * displacement {@code dt} by
 * <pre>
 * d = sgn(dt) max(0, |dt|-b)
 * </pre>
 * More generally, separate upper and lower deadband limits can be specified.
 * If a lower limit exceeds its upper limit, the band is empty and is
 * collapsed to the midpoint of the two limits.
 *
 * <p>When used with a {@link artisynth.core.mechmodels.FrameSpring
 * FrameSpring}, the deadband region is defined with respect to frame C if
 * the spring's {@code useTransformDC} property is {@code true} (the
 * default), and frame D if it is {@code false}. If the spring has a
 * non-identity rest pose, the region is instead defined with respect to the
 * rest pose frame R.
 *
 * <p>The translational deadband region is therefore a box. To confine the
 * relative position of two bodies to other shapes, such as cylinders or
 * spheres, a {@link artisynth.core.mechmodels.PointRegionForce
 * PointRegionForce} can be used instead.
 */
public class PowerFrameMaterial extends FrameMaterial {

   protected Vector3d myK = new Vector3d();
   protected Vector3i myExps = new Vector3i(1,1,1);
   protected Vector3d myD = new Vector3d();
   protected Vector3d myUpperDeadband = new Vector3d();
   protected Vector3d myLowerDeadband = new Vector3d();
   protected Vector3d myRotK = new Vector3d();
   protected Vector3i myRotExps = new Vector3i(1,1,1);
   protected Vector3d myRotD = new Vector3d();
   protected Vector3d myUpperRotDeadband = new Vector3d();
   protected Vector3d myLowerRotDeadband = new Vector3d();
   // x-y-z angles (degrees) from the most recent force computation
   protected Vector3d myRotaryXyzAngles = new Vector3d();

   public static PropertyList myProps =
      new PropertyList (PowerFrameMaterial.class, FrameMaterial.class);

   static {
      myProps.add (
         "stiffness", "translational stiffness", Vector3d.ZERO);
      myProps.add (
         "exponents",
         "exponents for translational forces", Vector3i.ONES, "[1,3]");
      myProps.add (
         "upperDeadband",
         "upper limits to the translational force deadband",
         Vector3d.ZERO);
      myProps.add (
         "lowerDeadband",
         "lower limits to the translational force deadband",
         Vector3d.ZERO);
      myProps.add (
         "damping", "translational damping", Vector3d.ZERO);
      myProps.add (
         "rotaryStiffness", "rotational stiffness", Vector3d.ZERO);
      myProps.add (
         "rotaryExponents",
         "exponents for rotational forces", Vector3i.ONES, "[1,3]");
      myProps.add (
         "upperRotaryDeadband",
         "upper limits to the rotation force deadband (radians)",
         Vector3d.ZERO);
      myProps.add (
         "lowerRotaryDeadband",
         "lower limits to the rotation force deadband (radians)",
         Vector3d.ZERO);
      myProps.add (
         "rotaryDamping", "rotational damping", Vector3d.ZERO);
      myProps.addReadOnly (
         "rotaryXyzAngles",
         "current x-y-z angles used for rotary forces (degrees)");
   }   

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }  

   public Vector3d getStiffness () {
      return myK;
   }

   public void setStiffness (double k) {
      myK.set (k, k, k);
   }

   public void setStiffness (double kx, double ky, double kz) {
      myK.set (kx, ky, kz);
   }

   public void setStiffness (Vector3d kvec) {
      myK.set (kvec);
   }

   public Vector3i getExponents () {
      return myExps;
   }

   public void setExponents (int n) {
      setExponents (new Vector3i (n, n, n));
   }

   public void setExponents (int nx, int ny, int nz) {
      setExponents (new Vector3i (nx, ny, nz));
   }

   public void setExponents (Vector3i nvec) {
      for (int i=0; i<3; i++) {
         int n = nvec.get(i);
         if (n <= 0 || n > 3) {
            throw new IllegalArgumentException (
               "exponent has value "+n+"; must be in the range [1,3]");
         }
         myExps.set (i, n);
      }
   }

   public Vector3d getUpperDeadband () {
      return myUpperDeadband;
   }

   public void setUpperDeadband (double db) {
      setUpperDeadband (db, db, db);
   }

   /**
    * Sets the upper limits of the translational deadband. If an upper limit
    * is less than its corresponding lower limit, the band for that component
    * is empty and is collapsed to the midpoint of the two limits.
    */
   public void setUpperDeadband (double dbx, double dby, double dbz) {
      myUpperDeadband.set (dbx, dby, dbz);
   }

   public void setUpperDeadband (Vector3d dbvec) {
      setUpperDeadband (dbvec.x, dbvec.y, dbvec.z);
   }

   public Vector3d getLowerDeadband () {
      return myLowerDeadband;
   }

   public void setLowerDeadband (double db) {
      setLowerDeadband (db, db, db);
   }

   /**
    * Sets the lower limits of the translational deadband. If a lower limit
    * exceeds its corresponding upper limit, the band for that component is
    * empty and is collapsed to the midpoint of the two limits.
    */
   public void setLowerDeadband (double dbx, double dby, double dbz) {
      myLowerDeadband.set (dbx, dby, dbz);
   }

   public void setLowerDeadband (Vector3d dbvec) {
      setLowerDeadband (dbvec.x, dbvec.y, dbvec.z);
   }

   /**
    * Sets symmetric translational deadband limits {@code [-|db|, |db|]}.
    */
   public void setDeadband (double db) {
      db = Math.abs (db);
      setUpperDeadband (db);
      setLowerDeadband (-db);
   }

   /**
    * Sets symmetric translational deadband limits {@code [-|dbx|, |dbx|]},
    * etc.
    */
   public void setDeadband (double dbx, double dby, double dbz) {
      dbx = Math.abs (dbx);
      dby = Math.abs (dby);
      dbz = Math.abs (dbz);
      setUpperDeadband (dbx, dby, dbz);
      setLowerDeadband (-dbx, -dby, -dbz);
   }

   public Vector3d getDamping() {
      return myD;
   }

   public void setDamping (double d) {
      myD.set (d, d, d);
   }

   public void setDamping (double dx, double dy, double dz) {
      myD.set (dx, dy, dz);
   }

   public void setDamping (Vector3d dvec) {
      myD.set (dvec);
   }

   public Vector3d getRotaryStiffness() {
      return myRotK;
   }

   public void setRotaryStiffness (double k) {
      myRotK.set (k, k, k);
   }

   public void setRotaryStiffness (double kx, double ky, double kz) {
      myRotK.set (kx, ky, kz);
   }

   public void setRotaryStiffness (Vector3d kvec) {
      myRotK.set (kvec);
   }
 
   public Vector3i getRotaryExponents () {
      return myRotExps;
   }

   public void setRotaryExponents (int n) {
      setRotaryExponents (new Vector3i (n, n, n));
   }

   public void setRotaryExponents (int nx, int ny, int nz) {
      setRotaryExponents (new Vector3i (nx, ny, nz));
   }

   public void setRotaryExponents (Vector3i nvec) {
      for (int i=0; i<3; i++) {
         int n = nvec.get(i);
         if (n <= 0 || n > 3) {
            throw new IllegalArgumentException (
               "exponent has value "+n+"; must be in the range [1,3]");
         }
         myRotExps.set (i, n);
      }
   }

   public Vector3d getUpperRotaryDeadband () {
      return myUpperRotDeadband;
   }

   public void setUpperRotaryDeadband (double db) {
      setUpperRotaryDeadband (db, db, db);
   }

   /**
    * Sets the upper limits of the rotational deadband (radians). If an upper
    * limit is less than its corresponding lower limit, the band for that
    * component is empty and is collapsed to the midpoint of the two limits.
    */
   public void setUpperRotaryDeadband (double dbx, double dby, double dbz) {
      myUpperRotDeadband.set (dbx, dby, dbz);
   }

   public void setUpperRotaryDeadband (Vector3d dbvec) {
      setUpperRotaryDeadband (dbvec.x, dbvec.y, dbvec.z);
   }

   public Vector3d getLowerRotaryDeadband () {
      return myLowerRotDeadband;
   }

   public void setLowerRotaryDeadband (double db) {
      setLowerRotaryDeadband (db, db, db);
   }

   /**
    * Sets the lower limits of the rotational deadband (radians). If a lower
    * limit exceeds its corresponding upper limit, the band for that component
    * is empty and is collapsed to the midpoint of the two limits.
    */
   public void setLowerRotaryDeadband (double dbx, double dby, double dbz) {
      myLowerRotDeadband.set (dbx, dby, dbz);
   }

   public void setLowerRotaryDeadband (Vector3d dbvec) {
      setLowerRotaryDeadband (dbvec.x, dbvec.y, dbvec.z);
   }

   /**
    * Sets symmetric rotational deadband limits {@code [-|db|, |db|]}.
    */
   public void setRotaryDeadband (double db) {
      db = Math.abs (db);
      setUpperRotaryDeadband (db);
      setLowerRotaryDeadband (-db);
   }

   /**
    * Sets symmetric rotational deadband limits {@code [-|dbx|, |dbx|]},
    * etc.
    */
   public void setRotaryDeadband (double dbx, double dby, double dbz) {
      dbx = Math.abs (dbx);
      dby = Math.abs (dby);
      dbz = Math.abs (dbz);
      setUpperRotaryDeadband (dbx, dby, dbz);
      setLowerRotaryDeadband (-dbx, -dby, -dbz);
   }

   /**
    * Returns the x-y-z angles (in degrees) of the rotational displacement
    * used in the most recent force or stiffness computation. These are the
    * angles, before the deadband is applied, that determine the rotational
    * forces and deadband behavior. The values are updated only when forces
    * or stiffnesses are computed, and so are not updated while the spring
    * using this material is disabled.
    *
    * @return current x-y-z angles (degrees)
    */
   public Vector3d getRotaryXyzAngles() {
      return new Vector3d (myRotaryXyzAngles);
   }

   public Vector3d getRotaryDamping() {
      return myRotD;
   }

   public void setRotaryDamping (double d) {
      myRotD.set (d, d, d);
   }

   public void setRotaryDamping (double dx, double dy, double dz) {
      myRotD.set (dx, dy, dz);
   }

   public void setRotaryDamping (Vector3d dvec) {
      myRotD.set (dvec);
   }

   public PowerFrameMaterial () {
      this (0, 1, 0, 1, 0, 0);
   }

   public PowerFrameMaterial (
      double k, int n, double kr, int nr, double d, double dr) {
      setStiffness (k);
      setExponents (n);
      setRotaryStiffness (kr);
      setRotaryExponents (nr);
      setDamping (d);
      setRotaryDamping (dr);
   }

   private static double applyDeadband (
      double dx, double lower, double upper) {
      if (dx > upper) {
         return dx-upper;
      }
      else if (dx < lower) {
         return dx-lower;
      }
      else {
         return 0;
      }
   }

   /**
    * Computes the translational force (excluding damping) for a position
    * {@code p}, and, if {@code J} is not null, its derivative with respect
    * to {@code p}.
    */
   protected void computeTranslationalForce (
      Vector3d f, Matrix3d J, Vector3d p) {

      if (J != null) {
         J.setZero();
      }
      // effective limits: empty bands (lower > upper) are collapsed to the
      // midpoint of their limits
      Vector3d lo = new Vector3d (myLowerDeadband);
      Vector3d up = new Vector3d (myUpperDeadband);
      for (int i=0; i<3; i++) {
         if (lo.get(i) > up.get(i)) {
            double mid = (lo.get(i) + up.get(i))/2;
            lo.set (i, mid);
            up.set (i, mid);
         }
      }
      double dx = applyDeadband (p.x, lo.x, up.x);
      double dy = applyDeadband (p.y, lo.y, up.y);
      double dz = applyDeadband (p.z, lo.z, up.z);
      f.set (myK.x*evalPower (dx, myExps.x),
             myK.y*evalPower (dy, myExps.y),
             myK.z*evalPower (dz, myExps.z));
      if (J != null) {
         J.m00 = myK.x*evalDeriv (dx, myExps.x);
         J.m11 = myK.y*evalDeriv (dy, myExps.y);
         J.m22 = myK.z*evalDeriv (dz, myExps.z);
      }
   }

   private void applyRotDeadband (double[] angs) {
      for (int i=0; i<3; i++) {
         double lo = myLowerRotDeadband.get(i);
         double up = myUpperRotDeadband.get(i);
         if (lo > up) {
            // empty band: collapse to the midpoint of the limits
            lo = up = (lo + up)/2;
         }
         angs[i] = applyDeadband (angs[i], lo, up);
      }
   }

   private static double evalPower (double dx, int exp) {
      if (dx == 0) {
         return 0;
      }
      double pow = 1.0;
      for (int i=0; i<exp; i++) {
         pow *= dx;
      }
      if (dx < 0 && pow > 0) {
         return -pow;
      }
      else {
         return pow;
      }
   }

   private static double evalDeriv (double dx, int exp) {
      if (dx == 0) {
         return 0;
      }
      double deriv = 1.0;
      for (int i=0; i<exp-1; i++) {
         deriv *= dx;
      }
      deriv *= exp;
      if (dx < 0 && deriv < 0) {
         return -deriv;
      }
      else {
         return deriv;
      }
   }

   public void computeF (
      Wrench wr, RigidTransform3d X21, Twist vel21, 
      RigidTransform3d initialX21) {

      // translational forces
      computeTranslationalForce (wr.f, null, X21.p);

      // get the x-y-z angles for computing the rotational forces
      RotationMatrix3d R = X21.R;
      double[] angs = new double[3];
      R.getXyz (angs);
      myRotaryXyzAngles.set (angs);
      myRotaryXyzAngles.scale (180/Math.PI);
      double cx = Math.cos(angs[0]);
      double sx = Math.sin(angs[0]);
      double cy = Math.cos(angs[1]);
      double sy = Math.sin(angs[1]);
      if (Math.abs(cy) < 1e-6) {
         // handle singularity
         cy = (cy > 0 ? 1e-6 : -1e-6);
      }
      // apply deadband
      applyRotDeadband (angs);

      // matrix Hinv maps angular velocity to x-y-z angle speeds
      double hi21 = -sx/cy;
      double hi22 = cx/cy;
      Matrix3d Hinv = new Matrix3d();
      Hinv.set (1, -sy*hi21, -sy*hi22, 0, cx, sx, 0, hi21, hi22);

      // compute generalized force f in angle space
      Vector3d f = new Vector3d();
      f.x = myRotK.x*evalPower (angs[0], myRotExps.x);
      f.y = myRotK.y*evalPower (angs[1], myRotExps.y);
      f.z = myRotK.z*evalPower (angs[2], myRotExps.z);
      // map f to frame moment using transpose of Hinv
      Hinv.mulTranspose (wr.m, f);

      // damping forces - currently computing using angular velocity
      // instead of angle speeds
      Vector3d v = vel21.v;
      Vector3d w = vel21.w;

      wr.f.x += myD.x*v.x;
      wr.f.y += myD.y*v.y;
      wr.f.z += myD.z*v.z;

      wr.m.x += myRotD.x*w.x;
      wr.m.y += myRotD.y*w.y;
      wr.m.z += myRotD.z*w.z;
   }

   public void computeDFdq (
      Matrix6d Jq, RigidTransform3d X21, Twist vel21, 
      RigidTransform3d initialX21, boolean symmetric) {

      Jq.setZero();
      
      // translational stiffness

      Vector3d ft = new Vector3d();
      Matrix3d Jt = new Matrix3d();
      computeTranslationalForce (ft, Jt, X21.p);
      Jq.setSubMatrix (0, 0, Jt);

      // get the x-y-z angles for computing the rotational forces
      RotationMatrix3d R = X21.R;
      double[] angs = new double[3];
      R.getXyz (angs);
      myRotaryXyzAngles.set (angs);
      myRotaryXyzAngles.scale (180/Math.PI);
      double cx = Math.cos(angs[0]);
      double sx = Math.sin(angs[0]);
      double cy = Math.cos(angs[1]);
      double sy = Math.sin(angs[1]);
      double ty;
      if (Math.abs(cy) < 1e-6) {
         // handle singularity
         cy = (cy > 0 ? 1e-6 : -1e-6);
      }
      ty = sy/cy;
      // apply deadband
      applyRotDeadband (angs);

      // matrix Hinv maps angular velocity to x-y-z angle speeds
      double hi21 = -sx/cy;
      double hi22 = cx/cy;
      Matrix3d Hinv = new Matrix3d();
      Hinv.set (1, -sy*hi21, -sy*hi22, 0, cx, sx, 0, hi21, hi22);

      // compute generalized force f in angle space
      Vector3d f = new Vector3d();
      f.x = myRotK.x*evalPower (angs[0], myRotExps.x);
      f.y = myRotK.y*evalPower (angs[1], myRotExps.y);
      f.z = myRotK.z*evalPower (angs[2], myRotExps.z);
      // compute generalized force derivatives in angle space
      Vector3d fderivs = new Vector3d();
      fderivs.x = myRotK.x*evalDeriv (angs[0], myRotExps.x);
      fderivs.y = myRotK.y*evalDeriv (angs[1], myRotExps.y);
      fderivs.z = myRotK.z*evalDeriv (angs[2], myRotExps.z);

      // compute rotary stiffness from f, fderivs, and Hinv:
      Matrix3d Jr = new Matrix3d();
      Jr.transpose (Hinv);
      Jr.mulCols (fderivs);
      if (!symmetric) {
         // add force dependent terms
         Jr.m10 += cx*ty*f.x - sx*f.y - cx*f.z/cy;
         Jr.m11 += (1+ty*ty)*sx*f.x - sx*ty*f.z/cy;
         Jr.m20 += sx*ty*f.x + cx*f.y - sx*f.z/cy;
         Jr.m21 += -(1+ty*ty)*cx*f.x + cx*ty*f.z/cy;
      }
      Jr.mul (Hinv);

      Jq.setSubMatrix (3, 3, Jr);
   }

   public void computeDFdu (
      Matrix6d Ju, RigidTransform3d X21, Twist vel21, 
      RigidTransform3d initialX21, boolean symmetric) {

      Ju.setZero();

      Ju.m00 = myD.x;
      Ju.m11 = myD.y;
      Ju.m22 = myD.z;
      
      Ju.m33 = myRotD.x;
      Ju.m44 = myRotD.y;
      Ju.m55 = myRotD.z;
   }

   public boolean equals (FrameMaterial mat) {
      if (!(mat instanceof PowerFrameMaterial)) {
         return false;
      }
      PowerFrameMaterial lm = (PowerFrameMaterial)mat;
      if (!myK.equals (lm.myK) ||
          !myExps.equals (lm.myExps) ||
          !myUpperDeadband.equals (lm.myUpperDeadband) ||
          !myLowerDeadband.equals (lm.myLowerDeadband) ||
          !myD.equals (lm.myD) ||
          !myRotK.equals (lm.myRotK) ||
          !myRotExps.equals (lm.myRotExps) ||
          !myUpperRotDeadband.equals (lm.myUpperRotDeadband) ||
          !myLowerRotDeadband.equals (lm.myLowerRotDeadband) ||
          !myRotD.equals (lm.myRotD)) {
         return false;
      }
      else {
         return super.equals (mat);
      }
   }

   public PowerFrameMaterial clone() {
      PowerFrameMaterial mat = (PowerFrameMaterial)super.clone();
      mat.myK = new Vector3d (myK);
      mat.myExps = new Vector3i (myExps);
      mat.myUpperDeadband = new Vector3d (myUpperDeadband);
      mat.myLowerDeadband = new Vector3d (myLowerDeadband);
      mat.myRotK = new Vector3d (myRotK);
      mat.myRotExps = new Vector3i (myRotExps);
      mat.myUpperRotDeadband = new Vector3d (myUpperRotDeadband);
      mat.myLowerRotDeadband = new Vector3d (myLowerRotDeadband);
      mat.myD = new Vector3d (myD);
      mat.myRotD = new Vector3d (myRotD);
      mat.myRotaryXyzAngles = new Vector3d (myRotaryXyzAngles);
      return mat;
   }
}

