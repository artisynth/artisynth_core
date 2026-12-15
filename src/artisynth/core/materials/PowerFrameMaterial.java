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
 * <p>The shape of the translational deadband region is controlled by the
 * {@code deadbandBoundary} property (see {@link DeadbandBoundary}). For
 * {@link DeadbandBoundary#CARTESIAN CARTESIAN} (the default), the region is
 * a box whose limits are given by the x, y, z components of the lower and
 * upper deadbands. For {@link DeadbandBoundary#CYLINDRICAL CYLINDRICAL} and
 * {@link DeadbandBoundary#SPHERICAL SPHERICAL}, the x, y, z components
 * instead give limits for the cylindrical coordinates (r, theta, z) or the
 * spherical coordinates (r, theta, phi), where theta is the azimuth angle
 * about the z axis and phi is the polar angle from the z axis. The region
 * is then bounded by cylinders or spheres (r limits), half-planes bounded by
 * the z axis (theta limits), z planes, and cones (phi limits). The
 * translational force is determined from the displacement {@code del}
 * between the current position and the nearest point in the region. {@code
 * del} is decomposed into components normal to the active bounding
 * surfaces, and the stiffnesses and exponents are then applied to these
 * components according to their surface family, with the x, y, z entries of
 * the stiffness and exponents corresponding to (r, theta, z) or (r, theta,
 * phi). For CARTESIAN regions, this reduces to the original component-wise
 * deadband behavior.
 *
 * <p>When used with a {@link artisynth.core.mechmodels.FrameSpring
 * FrameSpring}, the deadband region is defined with respect to frame C if
 * the spring's {@code useTransformDC} property is {@code true} (the
 * default), and frame D if it is {@code false}. If the spring has a
 * non-identity rest pose, the region is instead defined with respect to the
 * rest pose frame R.
 *
 * <p>For curvilinear regions, theta and phi limits are specified in
 * radians, consistent with the rotary deadbands. r limits are clipped to
 * [0, inf] and phi limits to [0, pi]. If the theta range is 2 pi or more,
 * theta is
 * unconstrained; otherwise, the theta limits define a wedge that may lie
 * anywhere on the circle (e.g., [17 pi/18, 19 pi/18]), with lower and upper
 * limits that are equal defining a single half-plane. Theta is ignored if
 * the region lies entirely on the z axis (i.e., r_u = 0, phi_u = 0, or phi_l
 * = pi). Translational damping is unaffected by the deadband boundary type.
 *
 * <p>If the curvilinear deadband region is non-convex (e.g., r_l &gt; 0, a
 * theta wedge exceeding pi, or a cone with phi_l &gt; 0 or phi_u &lt; pi),
 * the nearest point is not unique on certain surfaces outside the region
 * (such as the z axis inside an inner cylinder), and the force direction
 * changes discontinuously across them. Also, where surfaces of different
 * families meet non-orthogonally (at the z axis where two theta half-planes
 * meet, and at the origin), differing stiffnesses or exponents among the
 * families can produce small force discontinuities.
 */
public class PowerFrameMaterial extends FrameMaterial {

   /**
    * Specifies the boundary type of the translational deadband region.
    */
   public enum DeadbandBoundary {
      /**
       * Box defined by limits [x_l, x_u], [y_l, y_u], [z_l, z_u].
       */
      CARTESIAN,

      /**
       * Region defined by cylindrical coordinate limits [r_l, r_u],
       * [theta_l, theta_u], [z_l, z_u].
       */
      CYLINDRICAL,

      /**
       * Region defined by spherical coordinate limits [r_l, r_u],
       * [theta_l, theta_u], [phi_l, phi_u].
       */
      SPHERICAL
   };

   protected static final DeadbandBoundary DEFAULT_DEADBAND_BOUNDARY =
      DeadbandBoundary.CARTESIAN;
   protected DeadbandBoundary myDeadbandBoundary = DEFAULT_DEADBAND_BOUNDARY;

   // Ratio used to clamp the radial distances appearing in the denominators
   // of geometric stiffness terms, which become singular near the z axis or
   // origin. The clamped distance is at least RADIAL_CLAMP_RATIO times the
   // displacement magnitude, which bounds these terms to roughly
   // 1/RADIAL_CLAMP_RATIO times the material stiffness. Not final so that
   // it can be set to 0 for testing.
   static double RADIAL_CLAMP_RATIO = 0.1;

   private static final double TWO_PI = 2*Math.PI;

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
         "deadbandBoundary",
         "boundary type for the translational force deadband",
         DEFAULT_DEADBAND_BOUNDARY);
      myProps.add (
         "upperDeadband",
         "upper limits to the translational force deadband "+
         "(theta and phi in radians)",
         Vector3d.ZERO);
      myProps.add (
         "lowerDeadband",
         "lower limits to the translational force deadband "+
         "(theta and phi in radians)",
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

   /**
    * Queries the boundary type of the translational deadband region.
    *
    * @return translational deadband boundary type
    */
   public DeadbandBoundary getDeadbandBoundary () {
      return myDeadbandBoundary;
   }

   /**
    * Sets the boundary type of the translational deadband region. See
    * {@link DeadbandBoundary}.
    *
    * @param type translational deadband boundary type
    */
   public void setDeadbandBoundary (DeadbandBoundary type) {
      myDeadbandBoundary = type;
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

   private static double clip (double x, double lo, double hi) {
      return (x < lo ? lo : (x > hi ? hi : x));
   }

   /**
    * Returns true if angle {@code ang} lies within the wedge {@code [al,
    * al+aw]}, modulo 2 pi.
    */
   private static boolean inWedge (double ang, double al, double aw) {
      double off = ang - al;
      off -= TWO_PI*Math.floor (off/TWO_PI);
      return off <= aw;
   }

   /**
    * Adds s u v^T to J.
    */
   private static void addScaledOuter (
      Matrix3d J, double s, Vector3d u, Vector3d v) {
      J.m00 += s*u.x*v.x; J.m01 += s*u.x*v.y; J.m02 += s*u.x*v.z;
      J.m10 += s*u.y*v.x; J.m11 += s*u.y*v.y; J.m12 += s*u.y*v.z;
      J.m20 += s*u.z*v.x; J.m21 += s*u.z*v.y; J.m22 += s*u.z*v.z;
   }

   /**
    * Adds the force {@code k g(d) u} to f, where {@code g(d) = sgn(d)
    * |d|^n}, and (if J is not null) its derivative {@code k g'(d) u u^T} to
    * J.
    */
   private static void addDirectional (
      Vector3d f, Matrix3d J, double d, double k, int n, Vector3d u) {
      if (d != 0) {
         f.scaledAdd (k*evalPower (d, n), u);
         if (J != null) {
            addScaledOuter (J, k*evalDeriv (d, n), u, u);
         }
      }
   }

   // nearest feature types for SectorProjector
   private static final int INSIDE = 0;
   private static final int RADIAL = 1;
   private static final int RAY = 2;
   private static final int APEX = 3;

   /**
    * Finds the nearest point of a 2D annular sector to a given 2D point,
    * and computes the resulting 2D force and stiffness. The sector is
    * defined by radial limits {@code [rl, ru]} (with {@code 0 <= rl <= ru})
    * and, unless {@code full} is true, the angular limits {@code [al,
    * al+aw]}, with {@code 0 <= aw < 2 pi}. The two sector rays are indexed
    * by 0 (at angle {@code al}) and 1 (at angle {@code al+aw}).
    *
    * <p>The displacement to the nearest point is described using a radial
    * direction {@code u} and a normal direction {@code n} (obtained by
    * rotating {@code u} by pi/2), with displacement components {@code dr}
    * along {@code u} (radial family) and {@code da} along {@code n}
    * (angular family). For RADIAL, u is the radial direction of the point
    * and da = 0. For RAY, u is the ray direction. For APEX, the nearest point
    * is the origin, u is the direction of the point, and da is its distance,
    * which is treated isotropically as belonging to the angular family.
    */
   private static class SectorProjector {
      // sector definition
      double rl, ru;
      boolean full;
      double al, aw;

      // projection results
      int type;         // nearest feature: INSIDE, RADIAL, RAY, or APEX
      int ray;          // ray index for type RAY
      double rad;       // distance of the point from the origin
      double dr, da;    // radial and angular displacements
      double ux, uy;    // radial direction
      double nx, ny;    // normal direction
      double dist2;     // squared distance to the nearest point

      // 2D force and (symmetric) stiffness, in the (a,b) coordinates
      double fa, fb;
      double Jaa, Jab, Jbb;
      // coefficient of the n n^T stiffness term for RADIAL and APEX, arising
      // from the curvature of the radial direction
      double ncoef;

      SectorProjector (
         double rl, double ru, boolean full, double al, double aw) {
         this.rl = rl;
         this.ru = ru;
         this.full = full;
         this.al = al;
         this.aw = aw;
      }

      void project (double a, double b) {
         rad = Math.sqrt (a*a + b*b);
         double ang = Math.atan2 (b, a);
         if (full || rad == 0 || inWedge (ang, al, aw)) {
            // nearest point lies along the radial direction
            if (rad == 0) {
               ux = 1; uy = 0;
            }
            else {
               ux = a/rad; uy = b/rad;
            }
            dr = applyDeadband (rad, rl, ru);
            da = 0;
            type = (dr == 0 ? INSIDE : RADIAL);
            dist2 = dr*dr;
         }
         else {
            // nearest point lies on one of the two rays, or at the apex
            dist2 = Double.POSITIVE_INFINITY;
            for (int k=0; k<2; k++) {
               double beta = al + k*aw;
               double cb = Math.cos (beta);
               double sb = Math.sin (beta);
               double t = a*cb + b*sb;
               double s = -a*sb + b*cb;
               if (rl == 0 && t < 0) {
                  double d2 = rad*rad;
                  if (d2 < dist2) {
                     dist2 = d2;
                     type = APEX;
                  }
               }
               else {
                  double tc = clip (t, rl, ru);
                  double d2 = (t-tc)*(t-tc) + s*s;
                  if (d2 < dist2) {
                     dist2 = d2;
                     type = RAY;
                     ray = k;
                     ux = cb; uy = sb;
                     dr = t-tc;
                     da = s;
                  }
               }
            }
            if (type == APEX) {
               ux = a/rad; uy = b/rad;
               dr = 0;
               da = rad;
            }
         }
         nx = -uy; ny = ux;
      }

      /**
       * Computes the 2D force and stiffness, given the stiffnesses and
       * exponents for the radial and angular families.
       */
      void computeForce (double kr, int nr, double ka, int na) {
         double gu = 0;  // force along u
         double gn = 0;  // force along n
         double kuu = 0; // stiffness coefficient for u u^T
         double knn = 0; // stiffness coefficient for n n^T
         ncoef = 0;
         switch (type) {
            case RADIAL: {
               gu = kr*evalPower (dr, nr);
               kuu = kr*evalDeriv (dr, nr);
               ncoef = gu/Math.max (rad, RADIAL_CLAMP_RATIO*Math.abs(dr));
               knn = ncoef;
               break;
            }
            case RAY: {
               gu = kr*evalPower (dr, nr);
               gn = ka*evalPower (da, na);
               kuu = kr*evalDeriv (dr, nr);
               knn = ka*evalDeriv (da, na);
               break;
            }
            case APEX: {
               gu = ka*evalPower (da, na);
               kuu = ka*evalDeriv (da, na);
               ncoef = gu/da;
               knn = ncoef;
               break;
            }
            default: {
               break;
            }
         }
         fa = gu*ux + gn*nx;
         fb = gu*uy + gn*ny;
         Jaa = kuu*ux*ux + knn*nx*nx;
         Jab = kuu*ux*uy + knn*nx*ny;
         Jbb = kuu*uy*uy + knn*ny*ny;
      }

      /**
       * Adds the 2D force and stiffness to f and J (if not null), using
       * {@code A} and {@code B} as the 3D unit vectors corresponding to the
       * a and b axes.
       */
      void addForce (Vector3d f, Matrix3d J, Vector3d A, Vector3d B) {
         f.scaledAdd (fa, A);
         f.scaledAdd (fb, B);
         if (J != null) {
            addScaledOuter (J, Jaa, A, A);
            addScaledOuter (J, Jab, A, B);
            addScaledOuter (J, Jab, B, A);
            addScaledOuter (J, Jbb, B, B);
         }
      }
   }

   /**
    * Computes the translational force (excluding damping) for a position
    * {@code p}, and, if {@code J} is not null, its derivative with respect
    * to {@code p}.
    */
   protected void computeTranslationalForce (
      Vector3d f, Matrix3d J, Vector3d p) {

      f.setZero();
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
      switch (myDeadbandBoundary) {
         case CARTESIAN: {
            addDirectional (
               f, J, applyDeadband (p.x, lo.x, up.x), myK.x, myExps.x,
               Vector3d.X_UNIT);
            addDirectional (
               f, J, applyDeadband (p.y, lo.y, up.y), myK.y, myExps.y,
               Vector3d.Y_UNIT);
            addDirectional (
               f, J, applyDeadband (p.z, lo.z, up.z), myK.z, myExps.z,
               Vector3d.Z_UNIT);
            break;
         }
         case CYLINDRICAL: {
            computeCylindricalForce (f, J, p, lo, up);
            break;
         }
         case SPHERICAL: {
            computeSphericalForce (f, J, p, lo, up);
            break;
         }
         default: {
            throw new UnsupportedOperationException (
               "Deadband boundary "+myDeadbandBoundary+" not implemented");
         }
      }
   }

   private void computeCylindricalForce (
      Vector3d f, Matrix3d J, Vector3d p, Vector3d lo, Vector3d up) {

      // Region is the product of a 2D annular sector in (x,y) and an
      // interval in z, so the projections are independent.
      double rl = Math.max (lo.x, 0);
      double ru = Math.max (up.x, 0);
      double aw = up.y - lo.y;
      boolean full = (ru == 0 || aw >= TWO_PI);
      SectorProjector sp = new SectorProjector (rl, ru, full, lo.y, aw);
      sp.project (p.x, p.y);
      sp.computeForce (myK.x, myExps.x, myK.y, myExps.y);
      sp.addForce (f, J, Vector3d.X_UNIT, Vector3d.Y_UNIT);
      addDirectional (
         f, J, applyDeadband (p.z, lo.z, up.z), myK.z, myExps.z,
         Vector3d.Z_UNIT);
   }

   private void computeSphericalForce (
      Vector3d f, Matrix3d J, Vector3d p, Vector3d lo, Vector3d up) {

      double rl = Math.max (lo.x, 0);
      double ru = Math.max (up.x, 0);
      double phil = clip (lo.z, 0, Math.PI);
      double phiu = clip (up.z, 0, Math.PI);
      double aw = up.y - lo.y;
      // if the region lies on the z axis, theta is irrelevant
      boolean ignoreTheta =
         (ru == 0 || phiu == 0 || phil == Math.PI || aw >= TWO_PI);
      double rho = Math.sqrt (p.x*p.x + p.y*p.y);

      // Within a meridian half-plane, with coordinates (a,b) = (z, rho), the
      // region is a 2D annular sector with radial limits [rl, ru] and angular
      // limits [phil, phiu], with the angle measured from the z axis.
      if (ignoreTheta || rho == 0 ||
          inWedge (Math.atan2 (p.y, p.x), lo.y, aw)) {
         // The nearest point lies in the meridian half-plane containing p.
         // The resulting force rotates with this half-plane, producing an
         // additional stiffness term along the azimuthal direction.
         Vector3d erho = new Vector3d (1, 0, 0);
         if (rho != 0) {
            erho.set (p.x/rho, p.y/rho, 0);
         }
         SectorProjector sp = new SectorProjector (
            rl, ru, /*full=*/ru==0, phil, phiu-phil);
         sp.project (p.z, rho);
         sp.computeForce (myK.x, myExps.x, myK.z, myExps.z);
         sp.addForce (f, J, Vector3d.Z_UNIT, erho);
         if (J != null) {
            double coef;
            if (sp.type == RAY) {
               // force component along erho divided by (clamped) rho
               coef = 0;
               if (sp.fb != 0) {
                  coef = sp.fb/Math.max (
                     rho, RADIAL_CLAMP_RATIO*Math.sqrt(sp.dist2));
               }
            }
            else {
               coef = sp.ncoef;
            }
            Vector3d ethe = new Vector3d (-erho.y, erho.x, 0);
            addScaledOuter (J, coef, ethe, ethe);
         }
      }
      else {
         // p lies outside the theta wedge, so the nearest point lies on one
         // of the two bounding half-planes
         SectorProjector sp = null;
         double s = 0;
         double cbest = 0, sbest = 0;
         double dist2 = Double.POSITIVE_INFINITY;
         for (int k=0; k<2; k++) {
            double alpha = lo.y + k*aw;
            double ca = Math.cos (alpha);
            double sa = Math.sin (alpha);
            double t = p.x*ca + p.y*sa;   // in-plane radial coordinate
            double sk = -p.x*sa + p.y*ca; // distance normal to the plane
            SectorProjector spk = new SectorProjector (
               rl, ru, /*full=*/false, phil, phiu-phil);
            spk.project (p.z, t);
            double d2 = sk*sk + spk.dist2;
            if (d2 < dist2) {
               dist2 = d2;
               sp = spk;
               s = sk;
               cbest = ca;
               sbest = sa;
            }
         }
         Vector3d erho = new Vector3d (cbest, sbest, 0);
         Vector3d ethe = new Vector3d (-sbest, cbest, 0);
         boolean onAxis =
            (sp.type == RAY &&
             ((sp.ray == 0 && phil == 0) || (sp.ray == 1 && phiu == Math.PI)));
         if (onAxis) {
            // Nearest point is on the z axis where the two half-planes
            // meet. The displacement perpendicular to the axis is treated
            // isotropically using the theta stiffness, and the displacement
            // along the axis using the r stiffness.
            sp.computeForce (myK.x, myExps.x, 0, 1);
            sp.addForce (f, J, Vector3d.Z_UNIT, erho);
            addIsotropicXY (f, J, p.x, p.y, rho, myK.y, myExps.y);
         }
         else if (sp.type == APEX) {
            // Nearest point is the origin, which is equidistant via either
            // half-plane. Treat the displacement isotropically using the phi
            // stiffness, consistent with the apex case above.
            addIsotropic3d (f, J, p, myK.z, myExps.z);
         }
         else {
            sp.computeForce (myK.x, myExps.x, myK.z, myExps.z);
            sp.addForce (f, J, Vector3d.Z_UNIT, erho);
            addDirectional (f, J, s, myK.y, myExps.y, ethe);
         }
      }
   }

   /**
    * Adds an isotropic force {@code k g(|p|) u} to f, where {@code u} is the
    * unit vector along p, along with the corresponding stiffness to J.
    */
   private static void addIsotropic3d (
      Vector3d f, Matrix3d J, Vector3d p, double k, int n) {
      double d = p.norm();
      if (d == 0) {
         if (J != null && n == 1) {
            J.m00 += k;
            J.m11 += k;
            J.m22 += k;
         }
         return;
      }
      Vector3d u = new Vector3d();
      u.scale (1/d, p);
      double g = k*evalPower (d, n);
      f.scaledAdd (g, u);
      if (J != null) {
         double kuu = k*evalDeriv (d, n);
         double knn = g/d;
         // J += kuu u u^T + knn (I - u u^T)
         addScaledOuter (J, kuu-knn, u, u);
         J.m00 += knn;
         J.m11 += knn;
         J.m22 += knn;
      }
   }

   /**
    * Adds an isotropic force {@code k g(rho) u} to f, where {@code u} is the
    * unit vector along (x, y, 0) and {@code rho} is its length, along with
    * the corresponding stiffness to J.
    */
   private static void addIsotropicXY (
      Vector3d f, Matrix3d J, double x, double y, double rho,
      double k, int n) {
      if (rho == 0) {
         if (J != null && n == 1) {
            J.m00 += k;
            J.m11 += k;
         }
         return;
      }
      Vector3d u = new Vector3d (x/rho, y/rho, 0);
      double g = k*evalPower (rho, n);
      f.scaledAdd (g, u);
      if (J != null) {
         double kuu = k*evalDeriv (rho, n);
         double knn = g/rho;
         Vector3d v = new Vector3d (-u.y, u.x, 0);
         addScaledOuter (J, kuu, u, u);
         addScaledOuter (J, knn, v, v);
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
      if (myDeadbandBoundary != lm.myDeadbandBoundary ||
          !myK.equals (lm.myK) ||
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

