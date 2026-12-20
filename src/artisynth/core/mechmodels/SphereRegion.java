/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import java.util.List;

import maspack.geometry.GeometryTransformer;
import maspack.properties.PropertyList;
import maspack.util.DoubleInterval;

/**
 * Confinement region defined by limits on the spherical coordinates {@code
 * (r, theta, phi)} of the local frame, where {@code r} is the distance from
 * the origin, {@code theta} is the azimuth angle about the z axis, and {@code
 * phi} is the polar angle from the z axis. The region is bounded by spheres
 * (r limits), half-planes bounded by the z axis (theta limits; see {@link
 * RevolvedRegion#setThetaRange}) and cones (phi limits). The upper r limit
 * may be infinite. Angles are specified in degrees.
 *
 * <p>If the region is non-convex (e.g., the lower r limit is positive, the
 * theta range exceeds 180 degrees, or a cone with lower phi limit {@code > 0}
 * or upper phi limit {@code < 180}), the nearest boundary point is not unique
 * on certain surfaces, and forces derived from it may change discontinuously
 * across these.
 */
public class SphereRegion extends RevolvedRegion {

   protected static final DoubleInterval DEFAULT_RADIUS_RANGE =
      new DoubleInterval (0, 0.5);
   protected static final DoubleInterval DEFAULT_PHI_RANGE =
      new DoubleInterval (0, 180);

   protected double myRlo = 0;
   protected double myRhi = 0.5;
   // phi limits, in radians
   protected double myPhiLo = 0;
   protected double myPhiHi = Math.PI;

   public static PropertyList myProps =
      new PropertyList (SphereRegion.class, RevolvedRegion.class);

   static {
      myProps.add (
         "radiusRange", "range for the distance from the origin",
         DEFAULT_RADIUS_RANGE);
      myProps.add (
         "phiRange", "range for the polar angle from the z axis (degrees)",
         DEFAULT_PHI_RANGE);
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   public SphereRegion() {
      super();
   }

   /**
    * Creates an unnamed solid spherical region with a specified radius,
    * centered on the origin of its frame.
    *
    * @param r sphere radius
    */
   public SphereRegion (double r) {
      this (null, r);
   }

   /**
    * Creates a solid spherical region with a specified radius, centered on
    * the origin of its frame.
    *
    * @param name name of the region
    * @param r sphere radius
    */
   public SphereRegion (String name, double r) {
      this();
      setName (name);
      setRadiusRange (0, r);
   }

   public DoubleInterval getRadiusRange() {
      return new DoubleInterval (myRlo, myRhi);
   }

   /**
    * Sets the range for the distance from the origin. Negative limits are
    * clipped to 0, and the upper limit may be infinite.
    *
    * @param rng radius range
    */
   public void setRadiusRange (DoubleInterval rng) {
      checkInterval (rng, "radiusRange");
      myRlo = Math.max (0, rng.getLowerBound());
      myRhi = Math.max (0, rng.getUpperBound());
      invalidateProfile();
   }

   public void setRadiusRange (double lo, double hi) {
      setRadiusRange (new DoubleInterval (lo, hi));
   }

   public DoubleInterval getPhiRange() {
      return new DoubleInterval (
         Math.toDegrees(myPhiLo), Math.toDegrees(myPhiHi));
   }

   /**
    * Sets the range for the polar angle phi from the z axis, in
    * degrees. Limits are clipped to [0, 180].
    *
    * @param rng phi range (degrees)
    */
   public void setPhiRange (DoubleInterval rng) {
      checkInterval (rng, "phiRange");
      myPhiLo = clipPhi (Math.toRadians (rng.getLowerBound()));
      myPhiHi = clipPhi (Math.toRadians (rng.getUpperBound()));
      invalidateProfile();
   }

   public void setPhiRange (double lo, double hi) {
      setPhiRange (new DoubleInterval (lo, hi));
   }

   private static double clipPhi (double phi) {
      // snap values within rounding error of 0 or pi
      if (phi <= 1e-14) {
         return 0;
      }
      else if (phi >= Math.PI-1e-14) {
         return Math.PI;
      }
      return phi;
   }

   protected boolean isAxial() {
      return myRhi == 0 || myPhiHi == 0 || myPhiLo == Math.PI;
   }

   protected boolean profileContains (double s, double z) {
      if (s < 0) {
         return false;
      }
      double r = Math.sqrt (s*s + z*z);
      if (r == 0) {
         return myRlo == 0;
      }
      double phi = Math.atan2 (s, z);
      return (r >= myRlo && r <= myRhi && phi >= myPhiLo && phi <= myPhiHi);
   }

   protected void buildProfileEdges (List<ProfileEdge> edges, double rsize) {
      double rlo = myRlo;
      double rhi = myRhi;
      if (rsize > 0) {
         rhi = renderUpper (rlo, rhi, rsize);
      }
      // inner and outer spheres
      if (rlo > 0) {
         edges.add (ProfileEdge.createArc (rlo, myPhiLo, myPhiHi));
      }
      // the outer sphere is omitted if unbounded, which also leaves the
      // render mesh open
      if (myRhi != Double.POSITIVE_INFINITY && rhi > 0) {
         edges.add (ProfileEdge.createArc (rhi, myPhiLo, myPhiHi));
      }
      // cones
      edges.add (
         ProfileEdge.createSegment (
            0, 0, Math.sin(myPhiLo), Math.cos(myPhiLo), rlo, rhi,
            myPhiLo == 0));
      edges.add (
         ProfileEdge.createSegment (
            0, 0, Math.sin(myPhiHi), Math.cos(myPhiHi), rlo, rhi,
            myPhiHi == Math.PI));
   }

   protected double[][][] getProfilePatch (double rsize) {
      double rlo = myRlo;
      double rhi = renderUpper (myRlo, myRhi, rsize);
      int na = numArcSegments (myPhiHi-myPhiLo);
      double[][][] pts = new double[2][na+1][2];
      for (int j=0; j<=na; j++) {
         double phi = myPhiLo + j*(myPhiHi-myPhiLo)/na;
         double sp = Math.sin(phi);
         double cp = Math.cos(phi);
         pts[0][j][0] = rlo*sp;
         pts[0][j][1] = rlo*cp;
         pts[1][j][0] = rhi*sp;
         pts[1][j][1] = rhi*cp;
      }
      return pts;
   }

   protected double getAutoRenderSize() {
      return maxFiniteBound (0, myRlo, myRhi);
   }

   public void scaleDistance (double s) {
      super.scaleDistance (s);
      myRlo *= s;
      myRhi *= s;
      invalidateProfile();
   }

   protected GeometryTransformer.Constrainer getTransformConstrainer() {
      return new GeometryTransformer.UniformScalingConstrainer();
   }

   protected double[] getSizeParams() {
      return new double[] { myRlo, myRhi };
   }

   protected void setSizeParams (double[] params) {
      myRlo = params[0];
      myRhi = params[1];
      invalidateProfile();
   }

   protected void scaleSize (double sx, double sy, double sz) {
      myRlo *= sx;
      myRhi *= sx;
      invalidateProfile();
   }
}
