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
 * Confinement region defined by limits on the cylindrical coordinates {@code
 * (r, theta, z)} of the local frame, where {@code r} is the distance from the
 * z axis and {@code theta} is the azimuth angle about it. The region is
 * bounded by cylinders (r limits), half-planes bounded by the z axis (theta
 * limits; see {@link RevolvedRegion#setThetaRange}) and planes
 * perpendicular to z (z limits). The upper r limit and the z limits may be
 * infinite.
 *
 * <p>If the region is non-convex (e.g., the lower r limit is positive, or the
 * theta range exceeds 180 degrees), the nearest boundary point is not unique
 * on certain surfaces (such as the z axis inside an inner cylinder), and
 * forces derived from it may change discontinuously across these.
 */
public class CylinderRegion extends RevolvedRegion {

   protected static final DoubleInterval DEFAULT_RADIUS_RANGE =
      new DoubleInterval (0, 0.5);
   protected static final DoubleInterval DEFAULT_Z_RANGE =
      new DoubleInterval (-0.5, 0.5);

   protected double myRlo = 0;
   protected double myRhi = 0.5;
   protected double myZlo = -0.5;
   protected double myZhi = 0.5;

   public static PropertyList myProps =
      new PropertyList (CylinderRegion.class, RevolvedRegion.class);

   static {
      myProps.add (
         "radiusRange", "range for the distance from the z axis",
         DEFAULT_RADIUS_RANGE);
      myProps.add ("zRange", "range for the z coordinate", DEFAULT_Z_RANGE);
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   public CylinderRegion() {
      super();
   }

   /**
    * Creates an unnamed solid cylindrical region with a specified radius and
    * height, centered on the origin of its frame.
    *
    * @param r cylinder radius
    * @param h cylinder height
    */
   public CylinderRegion (double r, double h) {
      this (null, r, h);
   }

   /**
    * Creates a solid cylindrical region with a specified radius and height,
    * centered on the origin of its frame.
    *
    * @param name name of the region
    * @param r cylinder radius
    * @param h cylinder height
    */
   public CylinderRegion (String name, double r, double h) {
      this();
      setName (name);
      setRadiusRange (0, r);
      setZRange (-h/2, h/2);
   }

   public DoubleInterval getRadiusRange() {
      return new DoubleInterval (myRlo, myRhi);
   }

   /**
    * Sets the range for the distance from the z axis. Negative limits are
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

   public DoubleInterval getZRange() {
      return new DoubleInterval (myZlo, myZhi);
   }

   /**
    * Sets the range for the z coordinate. Either limit may be infinite.
    *
    * @param rng z range
    */
   public void setZRange (DoubleInterval rng) {
      checkInterval (rng, "zRange");
      myZlo = rng.getLowerBound();
      myZhi = rng.getUpperBound();
      invalidateProfile();
   }

   public void setZRange (double lo, double hi) {
      setZRange (new DoubleInterval (lo, hi));
   }

   protected boolean isAxial() {
      return myRhi == 0;
   }

   protected boolean profileContains (double s, double z) {
      return (s >= 0 && s >= myRlo && s <= myRhi && z >= myZlo && z <= myZhi);
   }

   protected void buildProfileEdges (List<ProfileEdge> edges, double rsize) {
      double rlo = myRlo;
      double rhi = myRhi;
      double zlo = myZlo;
      double zhi = myZhi;
      if (rsize > 0) {
         rhi = renderUpper (rlo, rhi, rsize);
         zlo = renderLower (myZlo, myZhi, rsize);
         zhi = renderUpper (myZlo, myZhi, rsize);
      }
      // inner and outer cylinders
      edges.add (
         ProfileEdge.createSegment (rlo, 0, 0, 1, zlo, zhi, rlo == 0));
      // edges for infinite limits are omitted, which also leaves the
      // render mesh open in unbounded directions
      if (myRhi != Double.POSITIVE_INFINITY) {
         edges.add (
            ProfileEdge.createSegment (rhi, 0, 0, 1, zlo, zhi, false));
      }
      // z planes
      if (myZlo != Double.NEGATIVE_INFINITY) {
         edges.add (
            ProfileEdge.createSegment (0, zlo, 1, 0, rlo, rhi, false));
      }
      if (myZhi != Double.POSITIVE_INFINITY) {
         edges.add (
            ProfileEdge.createSegment (0, zhi, 1, 0, rlo, rhi, false));
      }
   }

   protected double[][][] getProfilePatch (double rsize) {
      double rlo = myRlo;
      double rhi = renderUpper (myRlo, myRhi, rsize);
      double zlo = renderLower (myZlo, myZhi, rsize);
      double zhi = renderUpper (myZlo, myZhi, rsize);
      return new double[][][] {
         { { rlo, zlo }, { rlo, zhi } },
         { { rhi, zlo }, { rhi, zhi } } };
   }

   protected double getAutoRenderSize() {
      double max = maxFiniteBound (0, myRlo, myRhi);
      return maxFiniteBound (max, myZlo, myZhi);
   }

   public void scaleDistance (double s) {
      super.scaleDistance (s);
      myRlo *= s;
      myRhi *= s;
      myZlo *= s;
      myZhi *= s;
      invalidateProfile();
   }

   protected GeometryTransformer.Constrainer getTransformConstrainer() {
      return new AxialScalingConstrainer();
   }

   protected double[] getSizeParams() {
      return new double[] { myRlo, myRhi, myZlo, myZhi };
   }

   protected void setSizeParams (double[] params) {
      myRlo = params[0];
      myRhi = params[1];
      myZlo = params[2];
      myZhi = params[3];
      invalidateProfile();
   }

   protected void scaleSize (double sx, double sy, double sz) {
      myRlo *= sx;
      myRhi *= sx;
      myZlo *= sz;
      myZhi *= sz;
      invalidateProfile();
   }
}
