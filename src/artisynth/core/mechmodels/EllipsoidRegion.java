/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import maspack.geometry.GeometryTransformer;
import maspack.geometry.MeshFactory;
import maspack.geometry.PolygonalMesh;
import maspack.geometry.QuadraticUtils;
import maspack.matrix.Matrix3d;
import maspack.matrix.Point3d;
import maspack.matrix.Vector3d;
import maspack.properties.PropertyList;

/**
 * Confinement region defined by a solid ellipsoid, centered on the origin of
 * the local frame and aligned with its axes. Inside the ellipsoid, the
 * nearest boundary point is not unique on the medial surface, and forces
 * derived from it may change discontinuously across this.
 */
public class EllipsoidRegion extends ConfinementRegion {

   protected static final Vector3d DEFAULT_SEMI_AXIS_LENGTHS =
      new Vector3d (0.5, 0.5, 0.5);

   protected Vector3d mySemiAxisLengths =
      new Vector3d (DEFAULT_SEMI_AXIS_LENGTHS);

   public static PropertyList myProps =
      new PropertyList (EllipsoidRegion.class, ConfinementRegion.class);

   static {
      myProps.add (
         "semiAxisLengths", "semi-axis lengths of the ellipsoid",
         DEFAULT_SEMI_AXIS_LENGTHS);
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   public EllipsoidRegion() {
      super();
   }

   /**
    * Creates an unnamed ellipsoidal region with specified semi-axis lengths,
    * centered on the origin of its frame.
    *
    * @param a semi-axis length along x
    * @param b semi-axis length along y
    * @param c semi-axis length along z
    */
   public EllipsoidRegion (double a, double b, double c) {
      this (null, a, b, c);
   }

   /**
    * Creates an ellipsoidal region with specified semi-axis lengths.
    *
    * @param name name of the region
    * @param a semi-axis length along x
    * @param b semi-axis length along y
    * @param c semi-axis length along z
    */
   public EllipsoidRegion (String name, double a, double b, double c) {
      this();
      setName (name);
      setSemiAxisLengths (new Vector3d (a, b, c));
   }

   public Vector3d getSemiAxisLengths() {
      return new Vector3d (mySemiAxisLengths);
   }

   /**
    * Sets the semi-axis lengths of the ellipsoid, which must be positive.
    *
    * @param lengths semi-axis lengths
    */
   public void setSemiAxisLengths (Vector3d lengths) {
      if (lengths.minElement() <= 0) {
         throw new IllegalArgumentException (
            "semi-axis lengths must be positive");
      }
      mySemiAxisLengths.set (lengths);
      invalidateRenderMesh();
   }

   /**
    * {@inheritDoc}
    */
   public boolean isInside (Point3d q) {
      double x = q.x/mySemiAxisLengths.x;
      double y = q.y/mySemiAxisLengths.y;
      double z = q.z/mySemiAxisLengths.z;
      return x*x + y*y + z*z <= 1;
   }

   /**
    * {@inheritDoc}
    */
   public double nearestBoundaryPoint (Point3d c, Matrix3d dcdq, Point3d q) {
      double a = mySemiAxisLengths.x;
      double b = mySemiAxisLengths.y;
      double cz = mySemiAxisLengths.z;
      double d = QuadraticUtils.nearestPointEllipsoid (c, a, b, cz, q);
      if (dcdq != null) {
         // With q = c + d n, dc/dq = (I + d W)^{-1} restricted to the tangent
         // plane, where W is the shape operator. For the ellipsoid with
         // implicit function g = c^T D c - 1, D = diag(1/a^2, 1/b^2, 1/c^2),
         // W = P D P / |D c|, where P projects onto the tangent plane.
         Vector3d Dv = new Vector3d (c.x/(a*a), c.y/(b*b), c.z/(cz*cz));
         double gnorm = Dv.norm();
         Vector3d n = new Vector3d();
         n.scale (1/gnorm, Dv);
         Vector3d t0 = new Vector3d();
         Vector3d t1 = new Vector3d();
         t0.perpendicular (n);
         t0.normalize();
         t1.cross (n, t0);
         Vector3d D = new Vector3d (1/(a*a), 1/(b*b), 1/(cz*cz));
         double w00 = quadForm (t0, D, t0)/gnorm;
         double w01 = quadForm (t0, D, t1)/gnorm;
         double w11 = quadForm (t1, D, t1)/gnorm;
         // A = I + d W, in the (t0, t1) basis
         double a00 = 1 + d*w00;
         double a01 = d*w01;
         double a11 = 1 + d*w11;
         // eigen decomposition of A, with eigenvalues clamped from below
         // near centers of curvature
         double m = (a00+a11)/2;
         double h = Math.sqrt ((a00-a11)*(a00-a11)/4 + a01*a01);
         double l0 = m + h;
         double l1 = m - h;
         double v0x, v0y;
         if (h == 0) {
            v0x = 1;
            v0y = 0;
         }
         else if (a00 >= a11) {
            v0x = l0-a11;
            v0y = a01;
         }
         else {
            v0x = a01;
            v0y = l0-a00;
         }
         double vn = Math.sqrt (v0x*v0x + v0y*v0y);
         v0x /= vn;
         v0y /= vn;
         Vector3d u0 = new Vector3d();
         Vector3d u1 = new Vector3d();
         u0.combine (v0x, t0, v0y, t1);
         u1.cross (n, u0);
         dcdq.setZero();
         dcdq.addScaledOuterProduct (
            1/Math.max (l0, CURVATURE_CLAMP), u0, u0);
         dcdq.addScaledOuterProduct (
            1/Math.max (l1, CURVATURE_CLAMP), u1, u1);
      }
      return d;
   }

   private static double quadForm (Vector3d u, Vector3d D, Vector3d v) {
      return u.x*D.x*v.x + u.y*D.y*v.y + u.z*D.z*v.z;
   }

   protected double getAutoRenderSize() {
      return mySemiAxisLengths.maxElement();
   }

   protected PolygonalMesh createRenderMesh (double rsize) {
      PolygonalMesh mesh =
         MeshFactory.createSphere (1.0, myRenderResolution);
      mesh.scale (
         mySemiAxisLengths.x, mySemiAxisLengths.y, mySemiAxisLengths.z);
      return mesh;
   }

   public void scaleDistance (double s) {
      super.scaleDistance (s);
      mySemiAxisLengths.scale (s);
   }

   protected GeometryTransformer.Constrainer getTransformConstrainer() {
      return new AxisScalingConstrainer();
   }

   protected double[] getSizeParams() {
      return new double[] {
         mySemiAxisLengths.x, mySemiAxisLengths.y, mySemiAxisLengths.z };
   }

   protected void setSizeParams (double[] params) {
      mySemiAxisLengths.set (params[0], params[1], params[2]);
   }

   protected void scaleSize (double sx, double sy, double sz) {
      mySemiAxisLengths.x *= sx;
      mySemiAxisLengths.y *= sy;
      mySemiAxisLengths.z *= sz;
   }

   public EllipsoidRegion copy (
      int flags, java.util.Map<artisynth.core.modelbase.ModelComponent,
      artisynth.core.modelbase.ModelComponent> copyMap) {
      EllipsoidRegion comp = (EllipsoidRegion)super.copy (flags, copyMap);
      comp.mySemiAxisLengths = new Vector3d (mySemiAxisLengths);
      return comp;
   }
}
