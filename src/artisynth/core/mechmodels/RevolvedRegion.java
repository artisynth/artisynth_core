/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import java.util.ArrayList;
import java.util.List;

import maspack.geometry.PolygonalMesh;
import maspack.matrix.Matrix2d;
import maspack.matrix.Matrix3d;
import maspack.matrix.Point3d;
import maspack.matrix.Vector3d;
import maspack.properties.PropertyList;
import maspack.util.DoubleInterval;

/**
 * Base class for confinement regions formed by revolving a 2D profile region
 * about the z axis, through a range of azimuth angles theta. The profile lies
 * in the meridian half-plane, with coordinates {@code (s, z)}, where {@code s
 * >= 0} is the distance from the z axis. The theta range is specified in
 * degrees by the {@code thetaRange} property; if it spans 360 degrees or more,
 * the region is fully revolved and theta is unconstrained. Otherwise, the
 * region is bounded by two half-planes, bounded by the z axis, at the theta
 * limits.
 *
 * <p>Subclasses describe the profile region by implementing {@link
 * #profileContains}, {@link #buildProfileEdges} and {@link
 * #getProfilePatch}.
 *
 * <p>If the region is non-convex (e.g., the theta range exceeds 180 degrees,
 * or the profile is non-convex), the nearest boundary point is not unique on
 * certain surfaces, and forces derived from it may change discontinuously
 * across these.
 */
public abstract class RevolvedRegion extends ConfinementRegion {

   protected static final double TWO_PI = 2*Math.PI;

   protected static final DoubleInterval DEFAULT_THETA_RANGE =
      new DoubleInterval (-180, 180);

   // theta limits, in radians
   protected double myThetaLo = -Math.PI;
   protected double myThetaHi = Math.PI;

   // profile edges for computation, built on demand
   protected ArrayList<ProfileEdge> myEdges;

   public static PropertyList myProps =
      new PropertyList (RevolvedRegion.class, ConfinementRegion.class);

   static {
      myProps.add (
         "thetaRange", "range for the azimuth angle (degrees)",
         DEFAULT_THETA_RANGE);
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   /**
    * Describes a boundary edge of the 2D profile region, in {@code (s, z)}
    * coordinates. An edge is either a line segment {@code p0 + t u}, with
    * {@code t} in {@code [tlo, thi]} (where these limits may be infinite), or
    * a circular arc of radius {@code rad} centered at the origin, with points
    * {@code rad (sin a, cos a)} for {@code a} in {@code [alo, ahi]}, {@code 0
    * <= alo <= ahi <= pi}.
    */
   protected static class ProfileEdge {
      boolean isArc;
      boolean onAxis;  // true if the edge lies on the z axis
      // segment parameters
      double s0, z0;
      double us, uz;
      double tlo, thi;
      // arc parameters
      double rad;
      double alo, ahi;

      static ProfileEdge createSegment (
         double s0, double z0, double us, double uz,
         double tlo, double thi, boolean onAxis) {
         ProfileEdge e = new ProfileEdge();
         e.isArc = false;
         e.s0 = s0;
         e.z0 = z0;
         e.us = us;
         e.uz = uz;
         e.tlo = tlo;
         e.thi = thi;
         e.onAxis = onAxis;
         return e;
      }

      static ProfileEdge createArc (double rad, double alo, double ahi) {
         ProfileEdge e = new ProfileEdge();
         e.isArc = true;
         e.rad = rad;
         e.alo = alo;
         e.ahi = ahi;
         e.onAxis = false;
         return e;
      }
   }

   /**
    * Result of a 2D projection onto the profile: nearest point {@code (s,
    * z)}, its derivative {@code J} with respect to the query point, and the
    * squared distance.
    */
   protected static class Proj2d {
      double s, z;
      Matrix2d J = new Matrix2d();
      double d2 = Double.POSITIVE_INFINITY;

      void set (Proj2d p) {
         s = p.s;
         z = p.z;
         J.set (p.J);
         d2 = p.d2;
      }
   }

   public DoubleInterval getThetaRange() {
      return new DoubleInterval (
         Math.toDegrees(myThetaLo), Math.toDegrees(myThetaHi));
   }

   /**
    * Sets the range for the azimuth angle theta, in degrees. If the range
    * spans 360 degrees or more, theta is unconstrained. Otherwise, the
    * region lies within the wedge {@code [lo, hi]}, which may lie anywhere on
    * the circle (e.g., {@code [170, 190]}). Equal limits define a single
    * half-plane.
    *
    * @param rng theta range (degrees)
    */
   public void setThetaRange (DoubleInterval rng) {
      checkInterval (rng, "thetaRange");
      myThetaLo = Math.toRadians (rng.getLowerBound());
      myThetaHi = Math.toRadians (rng.getUpperBound());
      invalidateProfile();
   }

   public void setThetaRange (double lo, double hi) {
      setThetaRange (new DoubleInterval (lo, hi));
   }

   /**
    * Returns {@code true} if theta is unconstrained, either because the theta
    * range spans 360 degrees or more, or because the region lies on the z
    * axis.
    */
   protected boolean thetaIsFull() {
      return myThetaHi-myThetaLo >= TWO_PI || isAxial();
   }

   /**
    * Returns {@code true} if the profile region lies entirely on the z axis.
    */
   protected abstract boolean isAxial();

   /**
    * Queries whether a point {@code (s, z)} lies within the profile region.
    * Must return {@code false} if {@code s < 0}.
    */
   protected abstract boolean profileContains (double s, double z);

   /**
    * Builds the boundary edges of the profile region. Edges corresponding to
    * infinite limits must be omitted. If {@code rsize} is positive, the
    * extents of the remaining edges should be truncated for rendering, as
    * described for {@link #setRenderSize}, so that the render mesh is left
    * open in unbounded directions.
    *
    * @param edges returns the edges
    * @param rsize if positive, render size for truncating unbounded limits
    */
   protected abstract void buildProfileEdges (
      List<ProfileEdge> edges, double rsize);

   /**
    * Returns a grid of {@code (s, z)} points (as {@code pts[i][j][0..1]})
    * spanning the profile region, truncated for rendering using {@code
    * rsize}, for rendering the bounding half-planes.
    *
    * @param rsize render size for truncating unbounded limits
    * @return grid of profile points
    */
   protected abstract double[][][] getProfilePatch (double rsize);

   /**
    * Invalidates the profile edges and render mesh. Should be called whenever
    * the region geometry changes.
    */
   protected void invalidateProfile() {
      myEdges = null;
      invalidateRenderMesh();
   }

   protected List<ProfileEdge> getEdges() {
      if (myEdges == null) {
         myEdges = new ArrayList<>();
         buildProfileEdges (myEdges, 0);
      }
      return myEdges;
   }

   private static double clip (double x, double lo, double hi) {
      return (x < lo ? lo : (x > hi ? hi : x));
   }

   /**
    * Returns true if angle {@code ang} lies within the theta wedge, modulo 2
    * pi.
    */
   protected boolean inWedge (double ang) {
      double off = ang - myThetaLo;
      off -= TWO_PI*Math.floor (off/TWO_PI);
      return off <= myThetaHi-myThetaLo;
   }

   /**
    * Projects {@code (s, z)} onto a single profile edge.
    */
   protected static void projectToEdge (
      Proj2d p, ProfileEdge e, double s, double z) {
      if (!e.isArc) {
         double t = (s-e.s0)*e.us + (z-e.z0)*e.uz;
         double tc = clip (t, e.tlo, e.thi);
         p.s = e.s0 + tc*e.us;
         p.z = e.z0 + tc*e.uz;
         if (t > e.tlo && t < e.thi) {
            p.J.m00 = e.us*e.us;
            p.J.m01 = e.us*e.uz;
            p.J.m10 = e.us*e.uz;
            p.J.m11 = e.uz*e.uz;
         }
         else {
            p.J.setZero();
         }
      }
      else {
         double rho = Math.sqrt (s*s + z*z);
         double ang = (rho == 0 ? (e.alo+e.ahi)/2 : Math.atan2 (s, z));
         if (ang >= e.alo && ang <= e.ahi) {
            double sa = Math.sin(ang);
            double ca = Math.cos(ang);
            p.s = e.rad*sa;
            p.z = e.rad*ca;
            // tangential derivative is rad/rho, clamped near the origin
            double fac = e.rad/Math.max (
               rho, CURVATURE_CLAMP*Math.abs(rho-e.rad));
            // tangent direction is (cos a, -sin a)
            p.J.m00 = fac*ca*ca;
            p.J.m01 = -fac*ca*sa;
            p.J.m10 = -fac*ca*sa;
            p.J.m11 = fac*sa*sa;
         }
         else {
            // nearest point is one of the arc end points
            double s0 = e.rad*Math.sin(e.alo);
            double z0 = e.rad*Math.cos(e.alo);
            double s1 = e.rad*Math.sin(e.ahi);
            double z1 = e.rad*Math.cos(e.ahi);
            double d0 = (s-s0)*(s-s0) + (z-z0)*(z-z0);
            double d1 = (s-s1)*(s-s1) + (z-z1)*(z-z1);
            if (d0 <= d1) {
               p.s = s0;
               p.z = z0;
            }
            else {
               p.s = s1;
               p.z = z1;
            }
            p.J.setZero();
         }
      }
      p.d2 = (s-p.s)*(s-p.s) + (z-p.z)*(z-p.z);
   }

   /**
    * Projects {@code (s, z)} onto the boundary of the profile region,
    * optionally excluding edges that lie on the z axis. If there are no
    * edges, {@code p.d2} is set to infinity.
    */
   protected void projectToProfileBoundary (
      Proj2d p, double s, double z, boolean includeAxis) {
      Proj2d pe = new Proj2d();
      p.d2 = Double.POSITIVE_INFINITY;
      for (ProfileEdge e : getEdges()) {
         if (e.onAxis && !includeAxis) {
            continue;
         }
         projectToEdge (pe, e, s, z);
         if (pe.d2 < p.d2) {
            p.set (pe);
         }
      }
   }

   /**
    * Projects {@code (s, z)} onto the (closed) profile region.
    */
   protected void projectToProfile (Proj2d p, double s, double z) {
      if (profileContains (s, z)) {
         p.s = s;
         p.z = z;
         p.J.setIdentity();
         p.d2 = 0;
      }
      else {
         projectToProfileBoundary (p, s, z, /*includeAxis=*/true);
      }
   }

   /**
    * Sets {@code M} to {@code [a b] J [a b]^T}.
    */
   private static void setPlanarJacobian (
      Matrix3d M, Vector3d a, Vector3d b, Matrix2d J) {
      M.setZero();
      M.addScaledOuterProduct (J.m00, a, a);
      M.addScaledOuterProduct (J.m01, a, b);
      M.addScaledOuterProduct (J.m10, b, a);
      M.addScaledOuterProduct (J.m11, b, b);
   }

   /**
    * {@inheritDoc}
    */
   public boolean isInside (Point3d q) {
      double s = Math.sqrt (q.x*q.x + q.y*q.y);
      boolean inWedge =
         (thetaIsFull() || s == 0 || inWedge (Math.atan2 (q.y, q.x)));
      return inWedge && profileContains (s, q.z);
   }

   /**
    * {@inheritDoc}
    */
   public double nearestBoundaryPoint (Point3d c, Matrix3d dcdq, Point3d q) {
      // The region boundary consists of (a) the revolved profile boundary
      // (excluding edges on the z axis), and (b) if theta is constrained, the
      // profile regions lying in the two half-planes at the theta limits. If
      // the azimuth of q lies within the wedge, the nearest point on (a) lies
      // in the meridian half-plane containing q.
      boolean full = thetaIsFull();
      double s = Math.sqrt (q.x*q.x + q.y*q.y);
      boolean inWedge = (full || s == 0 || inWedge (Math.atan2 (q.y, q.x)));
      boolean inside = inWedge && profileContains (s, q.z);
      double best = Double.POSITIVE_INFINITY;
      Proj2d p = new Proj2d();
      Vector3d ez = Vector3d.Z_UNIT;

      if (inWedge) {
         projectToProfileBoundary (p, s, q.z, /*includeAxis=*/false);
         if (p.d2 < best) {
            best = p.d2;
            Vector3d er = new Vector3d();
            if (s > 0) {
               er.set (q.x/s, q.y/s, 0);
            }
            else {
               double mid = full ? 0 : (myThetaLo+myThetaHi)/2;
               er.set (Math.cos(mid), Math.sin(mid), 0);
            }
            c.set (p.s*er.x, p.s*er.y, p.z);
            if (dcdq != null) {
               setPlanarJacobian (dcdq, er, ez, p.J);
               if (p.s != 0) {
                  // c rotates with the meridian half-plane of q
                  double fac = p.s/Math.max (
                     s, CURVATURE_CLAMP*Math.abs(p.s-s));
                  Vector3d et = new Vector3d (-er.y, er.x, 0);
                  dcdq.addScaledOuterProduct (fac, et, et);
               }
            }
         }
      }
      if (!full) {
         for (int k=0; k<2; k++) {
            double alpha = (k == 0 ? myThetaLo : myThetaHi);
            Vector3d ea = new Vector3d (Math.cos(alpha), Math.sin(alpha), 0);
            double t = q.x*ea.x + q.y*ea.y; // in-plane distance from the axis
            double w = -q.x*ea.y + q.y*ea.x; // distance normal to the plane
            projectToProfile (p, t, q.z);
            double d2 = p.d2 + w*w;
            if (d2 < best) {
               best = d2;
               c.set (p.s*ea.x, p.s*ea.y, p.z);
               if (dcdq != null) {
                  setPlanarJacobian (dcdq, ea, ez, p.J);
               }
            }
         }
      }
      if (best == Double.POSITIVE_INFINITY) {
         return Double.NEGATIVE_INFINITY;
      }
      double d = Math.sqrt (best);
      return inside ? -d : d;
   }

   /**
    * Returns the number of segments to use when rendering an arc spanning
    * {@code ang} radians.
    */
   protected int numArcSegments (double ang) {
      return Math.max (1, (int)Math.ceil (myRenderResolution*ang/TWO_PI));
   }

   protected PolygonalMesh createRenderMesh (double rsize) {
      PolygonalMesh mesh = new PolygonalMesh();
      if (isAxial()) {
         return mesh;
      }
      boolean full = thetaIsFull();
      double thetaLo = full ? 0 : myThetaLo;
      double thetaRng = full ? TWO_PI : myThetaHi-myThetaLo;
      int nth = numArcSegments (thetaRng);
      double[] cos = new double[nth+1];
      double[] sin = new double[nth+1];
      for (int j=0; j<=nth; j++) {
         double ang = thetaLo + j*thetaRng/nth;
         cos[j] = Math.cos(ang);
         sin[j] = Math.sin(ang);
      }
      // revolved profile edges
      ArrayList<ProfileEdge> edges = new ArrayList<>();
      buildProfileEdges (edges, rsize);
      for (ProfileEdge e : edges) {
         if (e.onAxis) {
            continue;
         }
         double[] ss, zz;
         if (!e.isArc) {
            ss = new double[] { e.s0+e.tlo*e.us, e.s0+e.thi*e.us };
            zz = new double[] { e.z0+e.tlo*e.uz, e.z0+e.thi*e.uz };
         }
         else {
            int na = numArcSegments (e.ahi-e.alo);
            ss = new double[na+1];
            zz = new double[na+1];
            for (int i=0; i<=na; i++) {
               double a = e.alo + i*(e.ahi-e.alo)/na;
               ss[i] = e.rad*Math.sin(a);
               zz[i] = e.rad*Math.cos(a);
            }
         }
         Point3d[][] pts = new Point3d[ss.length][nth+1];
         for (int i=0; i<ss.length; i++) {
            for (int j=0; j<=nth; j++) {
               pts[i][j] = new Point3d (ss[i]*cos[j], ss[i]*sin[j], zz[i]);
            }
         }
         addGridPatch (mesh, pts);
      }
      // bounding half-planes
      if (!full) {
         double[][][] sz = getProfilePatch (rsize);
         for (int k=0; k<2; k++) {
            double alpha = (k == 0 ? myThetaLo : myThetaHi);
            double ca = Math.cos(alpha);
            double sa = Math.sin(alpha);
            Point3d[][] pts = new Point3d[sz.length][sz[0].length];
            for (int i=0; i<sz.length; i++) {
               for (int j=0; j<sz[0].length; j++) {
                  double s = sz[i][j][0];
                  pts[i][j] = new Point3d (s*ca, s*sa, sz[i][j][1]);
               }
            }
            addGridPatch (mesh, pts);
         }
      }
      return mesh;
   }

   public RevolvedRegion copy (
      int flags, java.util.Map<artisynth.core.modelbase.ModelComponent,
      artisynth.core.modelbase.ModelComponent> copyMap) {
      RevolvedRegion comp = (RevolvedRegion)super.copy (flags, copyMap);
      comp.myEdges = null;
      return comp;
   }
}
