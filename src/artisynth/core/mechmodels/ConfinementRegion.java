/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import java.util.ArrayList;
import java.util.Map;

import artisynth.core.modelbase.ModelComponent;
import artisynth.core.modelbase.TransformGeometryContext;
import maspack.geometry.GeometryTransformer;
import maspack.geometry.PolygonalMesh;
import maspack.geometry.Vertex3d;
import maspack.matrix.AffineTransform3d;
import maspack.matrix.AffineTransform3dBase;
import maspack.matrix.Matrix3d;
import maspack.matrix.PolarDecomposition3d;
import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.Vector3d;
import maspack.properties.PropertyList;
import maspack.render.RenderList;
import maspack.render.RenderProps;
import maspack.render.Renderer;
import maspack.render.Renderer.FaceStyle;
import maspack.util.DoubleInterval;

/**
 * Base class for a volumetric region, defined with respect to a coordinate
 * frame, that can be used (e.g., by {@link PointRegionForce}) to confine
 * points within, or exclude them from, the region. The region's geometry is
 * defined in the local coordinates of the frame, and the frame itself may be
 * positioned in space or attached to another frame (e.g., using {@link
 * MechModel#attachFrame}). Regions are never dynamic.
 *
 * <p>Subclasses must implement {@link #isInside} and {@link
 * #nearestBoundaryPoint}, which describe the region geometry, together with
 * {@link #createRenderMesh} and {@link #getAutoRenderSize}, which control how
 * it is rendered. Region boundaries may be open, in which case
 * the {@code renderSize} property controls how much of the region is
 * rendered.
 */
public abstract class ConfinementRegion extends Frame {

   /**
    * Clamp ratio used to bound the tangential derivative terms of a
    * nearest-point projection when a point approaches the center of
    * curvature of a curved surface, where the derivative becomes infinite.
    */
   static double CURVATURE_CLAMP = 0.1;

   protected static final double DEFAULT_RENDER_SIZE = -1;
   protected double myRenderSize = DEFAULT_RENDER_SIZE;

   protected static final int DEFAULT_RENDER_RESOLUTION = 64;
   // number of segments used to render a full circle
   protected int myRenderResolution = DEFAULT_RENDER_RESOLUTION;

   protected PolygonalMesh myRenderMesh;

   public static PropertyList myProps =
      new PropertyList (ConfinementRegion.class, Frame.class);

   static {
      myProps.add (
         "renderSize",
         "size used to truncate unbounded parts of the region for "+
         "rendering; a non-positive value implies automatic sizing",
         DEFAULT_RENDER_SIZE);
      myProps.add (
         "renderResolution",
         "number of segments used to render a full circle",
         DEFAULT_RENDER_RESOLUTION, "[3,inf]");
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   public ConfinementRegion() {
      super();
      setRenderProps (createRenderProps());
   }

   /**
    * Queries the size used to truncate unbounded parts of this region for
    * rendering. See {@link #setRenderSize}.
    *
    * @return render size for unbounded regions
    */
   public double getRenderSize() {
      return myRenderSize;
   }

   /**
    * Sets the size used to truncate unbounded parts of this region for
    * rendering. Unbounded coordinate ranges are rendered with a width of
    * {@code size}, centered about the origin where possible, or otherwise
    * extending {@code size/2} from the finite bound. A non-positive value
    * (the default) causes the size to be determined automatically
    * from the finite bounds of the region (see {@link
    * #getEffectiveRenderSize}).
    *
    * @param size render size for unbounded regions
    */
   public void setRenderSize (double size) {
      if (size != myRenderSize) {
         myRenderSize = size;
         invalidateRenderMesh();
      }
   }

   /**
    * Returns the render size actually used for truncating unbounded parts of
    * this region. This is the value of {@code renderSize} if that is
    * positive, or otherwise twice the largest magnitude of the region's
    * finite bounds (i.e., the largest distance of a finite bound from the
    * origin), or 1 if this is 0. Using only bound magnitudes, and not widths
    * between bounds, ensures that making a bound infinite reduces the size
    * only if that bound had the largest magnitude.
    *
    * @return effective render size
    */
   public double getEffectiveRenderSize() {
      if (myRenderSize > 0) {
         return myRenderSize;
      }
      double size = 2*getAutoRenderSize();
      return size > 0 ? size : 1.0;
   }

   /**
    * Queries the number of segments used to render a full circle.
    *
    * @return render resolution
    */
   public int getRenderResolution() {
      return myRenderResolution;
   }

   /**
    * Sets the number of segments used to render a full circle. Arcs are
    * rendered with a proportional number of segments.
    *
    * @param res render resolution
    */
   public void setRenderResolution (int res) {
      res = Math.max (res, 3);
      if (res != myRenderResolution) {
         myRenderResolution = res;
         invalidateRenderMesh();
      }
   }

   /**
    * Returns the largest magnitude of this region's finite bounds, used for
    * determining the render size automatically. Should return 0 if there are
    * no finite bounds.
    *
    * @return largest finite bound magnitude
    */
   protected abstract double getAutoRenderSize();

   /**
    * Queries whether a point lies inside this region (including its
    * boundary).
    *
    * @param q point to query, in local (frame) coordinates
    * @return {@code true} if {@code q} is inside the region
    */
   public abstract boolean isInside (Point3d q);

   /**
    * Finds the nearest point {@code c} on the boundary of this region to a
    * point {@code q}, and returns the signed distance from {@code c} to
    * {@code q}, which is positive if {@code q} is outside the region and
    * negative if it is inside. If the region has no boundary (i.e., it is
    * all of space), {@code Double.NEGATIVE_INFINITY} is returned and {@code
    * c} and {@code dcdq} are undefined. All quantities are in local (frame)
    * coordinates.
    *
    * <p>If {@code dcdq} is not {@code null}, it returns the derivative of
    * {@code c} with respect to {@code q}. This is symmetric, and the
    * direction {@code q - c} lies in its null space. Where the nearest point
    * is not unique (e.g., on medial surfaces inside the region), one of the
    * candidates is returned and its derivative is that of the corresponding
    * local projection. Derivative terms arising from curvature are clamped
    * near centers of curvature, where they would otherwise become unbounded.
    *
    * @param c returns the nearest boundary point
    * @param dcdq if not {@code null}, returns the derivative of {@code c}
    * with respect to {@code q}
    * @param q point to query
    * @return signed distance from the boundary
    */
   public abstract double nearestBoundaryPoint (
      Point3d c, Matrix3d dcdq, Point3d q);

   /**
    * Computes the signed distance of a point from the boundary of this
    * region, which is positive outside the region and negative inside.
    *
    * @param pw point to query, in world coordinates
    * @return signed distance from the boundary
    */
   public double distance (Point3d pw) {
      Point3d q = new Point3d();
      computePointLocation (q, pw);
      return nearestBoundaryPoint (new Point3d(), null, q);
   }

   // ----- rendering -----

   /**
    * Creates a mesh, in local coordinates, for rendering this region.
    * Unbounded coordinate ranges should be truncated as described for
    * {@link #setRenderSize}, using {@code rsize} as the render size.
    *
    * @param rsize render size for truncating unbounded ranges
    * @return render mesh
    */
   protected abstract PolygonalMesh createRenderMesh (double rsize);

   /**
    * Invalidates the render mesh, so that it is rebuilt the next time it is
    * needed. Should be called whenever the region geometry changes.
    */
   protected void invalidateRenderMesh() {
      myRenderMesh = null;
   }

   /**
    * Returns the mesh, in local coordinates, used to render this region.
    *
    * @return render mesh
    */
   public PolygonalMesh getRenderMesh() {
      if (myRenderMesh == null) {
         myRenderMesh = createRenderMesh (getEffectiveRenderSize());
      }
      return myRenderMesh;
   }

   /**
    * Adds a grid patch to a mesh, formed from quads connecting adjacent
    * points in the array {@code pts[i][j]}. If all the points in a row
    * {@code i} are identical (as happens when a profile point on the axis is
    * revolved), they are merged into a single vertex, and the adjacent quads
    * are reduced to triangles.
    *
    * @param mesh mesh to add the patch to
    * @param pts grid of patch points
    */
   protected static void addGridPatch (PolygonalMesh mesh, Point3d[][] pts) {
      int ni = pts.length;
      int nj = pts[0].length;
      Vertex3d[][] vtxs = new Vertex3d[ni][nj];
      for (int i=0; i<ni; i++) {
         boolean collapsed = true;
         for (int j=1; j<nj; j++) {
            if (!pts[i][j].equals (pts[i][0])) {
               collapsed = false;
               break;
            }
         }
         for (int j=0; j<nj; j++) {
            if (collapsed && j > 0) {
               vtxs[i][j] = vtxs[i][0];
            }
            else {
               vtxs[i][j] = mesh.addVertex (pts[i][j]);
            }
         }
      }
      ArrayList<Vertex3d> face = new ArrayList<>(4);
      for (int i=0; i<ni-1; i++) {
         for (int j=0; j<nj-1; j++) {
            face.clear();
            Vertex3d[] quad = new Vertex3d[] {
               vtxs[i][j], vtxs[i+1][j], vtxs[i+1][j+1], vtxs[i][j+1] };
            for (Vertex3d v : quad) {
               if (!face.contains (v)) {
                  face.add (v);
               }
            }
            if (face.size() >= 3) {
               mesh.addFace (face.toArray (new Vertex3d[0]));
            }
         }
      }
   }

   /**
    * Returns the lower limit to use when rendering an interval, truncating it
    * if it is unbounded (see {@link #setRenderSize}).
    */
   protected static double renderLower (double lo, double hi, double rsize) {
      double h = rsize/2;
      if (lo == Double.NEGATIVE_INFINITY) {
         return (hi == Double.POSITIVE_INFINITY ? -h : Math.min (-h, hi-h));
      }
      return lo;
   }

   /**
    * Returns the upper limit to use when rendering an interval, truncating it
    * if it is unbounded (see {@link #setRenderSize}).
    */
   protected static double renderUpper (double lo, double hi, double rsize) {
      double h = rsize/2;
      if (hi == Double.POSITIVE_INFINITY) {
         return (lo == Double.NEGATIVE_INFINITY ? h : Math.max (h, lo+h));
      }
      return hi;
   }

   /**
    * Updates {@code max} with the magnitudes of the finite bounds of an
    * interval, for use in computing the automatic render size.
    */
   protected static double maxFiniteBound (
      double max, double lo, double hi) {
      if (!Double.isInfinite (lo)) {
         max = Math.max (max, Math.abs(lo));
      }
      if (!Double.isInfinite (hi)) {
         max = Math.max (max, Math.abs(hi));
      }
      return max;
   }

   /**
    * Checks that an interval has {@code lower <= upper}, throwing an
    * exception otherwise.
    */
   protected static void checkInterval (DoubleInterval rng, String name) {
      if (rng.getLowerBound() > rng.getUpperBound()) {
         throw new IllegalArgumentException (
            name+" lower bound "+rng.getLowerBound()+
            " exceeds upper bound "+rng.getUpperBound());
      }
   }

   static protected RenderProps defaultRenderProps (Frame host) {
      RenderProps props = RenderProps.createRenderProps (host);
      props.setFaceStyle (FaceStyle.FRONT_AND_BACK);
      return props;
   }

   public RenderProps createRenderProps() {
      return defaultRenderProps (this);
   }

   public void prerender (RenderList list) {
      super.prerender (list);
      PolygonalMesh mesh = getRenderMesh();
      mesh.setMeshToWorld (getPose());
      mesh.prerender (myRenderProps);
   }

   public void updateBounds (Vector3d pmin, Vector3d pmax) {
      super.updateBounds (pmin, pmax);
      PolygonalMesh mesh = getRenderMesh();
      RigidTransform3d TRW = getPose();
      Point3d pw = new Point3d();
      for (int i=0; i<mesh.numVertices(); i++) {
         pw.transform (TRW, mesh.getVertex(i).pnt);
         pw.updateBounds (pmin, pmax);
      }
   }

   public void render (Renderer renderer, int flags) {
      super.render (renderer, flags);
      if (myRenderMesh != null) {
         if (isSelected()) {
            flags |= Renderer.HIGHLIGHT;
         }
         myRenderMesh.render (renderer, myRenderProps, flags);
      }
   }

   public void scaleDistance (double s) {
      super.scaleDistance (s);
      if (myRenderSize > 0) {
         myRenderSize *= s;
      }
      invalidateRenderMesh();
   }

   /**
    * Returns the constrainer used to restrict the local scaling applied by
    * {@link #transformGeometry}, so that it is compatible with the region's
    * geometry.
    */
   protected abstract GeometryTransformer.Constrainer getTransformConstrainer();

   /**
    * Returns the region's size parameters, for saving and restoring by
    * {@link #transformGeometry}.
    */
   protected abstract double[] getSizeParams();

   /**
    * Sets the region's size parameters, as returned by {@link
    * #getSizeParams}.
    */
   protected abstract void setSizeParams (double[] params);

   /**
    * Scales the region's size by {@code sx}, {@code sy} and {@code sz} along
    * its local x, y and z axes. The scale factors will be consistent with the
    * constrainer returned by {@link #getTransformConstrainer}.
    */
   protected abstract void scaleSize (double sx, double sy, double sz);

   public void transformGeometry (
      GeometryTransformer gtr, TransformGeometryContext context, int flags) {

      // Scale the region's size, using the local affine transform induced by
      // the transformation, restricted by the transform constrainer.
      if (gtr.isRestoring()) {
         setSizeParams (gtr.restoreObject ((double[])null));
         myRenderSize = gtr.restoreObject (myRenderSize);
      }
      else {
         if (gtr.isSaving()) {
            gtr.saveObject (getSizeParams());
            gtr.saveObject (myRenderSize);
         }
         AffineTransform3d XL = gtr.computeLocalAffineTransform (
            getPose(), getTransformConstrainer());
         // take abs() since diagonal entries could be negative if XL is a
         // reflection
         double sx = Math.abs (XL.A.m00);
         double sy = Math.abs (XL.A.m11);
         double sz = Math.abs (XL.A.m22);
         scaleSize (sx, sy, sz);
         if (myRenderSize > 0) {
            myRenderSize *= Math.cbrt (sx*sy*sz);
         }
      }
      invalidateRenderMesh();
      super.transformGeometry (gtr, context, flags);
   }

   /**
    * Constrains an affine transform so that, in local coordinates, it
    * produces only scaling along the x, y and z axes.
    */
   protected static class AxisScalingConstrainer
      implements GeometryTransformer.Constrainer {

      public void apply (AffineTransform3dBase X) {
         if (X instanceof AffineTransform3d) {
            if (!X.equals (AffineTransform3d.IDENTITY)) {
               AffineTransform3d XA = (AffineTransform3d)X;
               Matrix3d A = new Matrix3d (XA.A);
               // factor A into A = Q P and remove the off-diagonal terms of P
               PolarDecomposition3d pd = new PolarDecomposition3d (A);
               Matrix3d P = pd.getP();
               A.setDiagonal (P.m00, P.m11, P.m22);
               A.mul (pd.getQ(), A);
               XA.A.set (A);
               XA.p.setZero();
            }
         }
         else if (X instanceof RigidTransform3d) {
            ((RigidTransform3d)X).set (RigidTransform3d.IDENTITY);
         }
      }

      public boolean isReflecting() {
         return false;
      }
   }

   /**
    * Constrains an affine transform so that, in local coordinates, it
    * produces uniform scaling in the x-y plane and scaling along z.
    */
   protected static class AxialScalingConstrainer
      implements GeometryTransformer.Constrainer {

      public void apply (AffineTransform3dBase X) {
         if (X instanceof AffineTransform3d) {
            if (!X.equals (AffineTransform3d.IDENTITY)) {
               AffineTransform3d XA = (AffineTransform3d)X;
               Matrix3d A = new Matrix3d (XA.A);
               // factor A into A = Q P and replace P with a diagonal matrix
               // whose x-y scaling gives the same x-y area change
               PolarDecomposition3d pd = new PolarDecomposition3d (A);
               Matrix3d P = pd.getP();
               double sxy = Math.sqrt (Math.abs (P.m00*P.m11 - P.m01*P.m10));
               A.setDiagonal (sxy, sxy, P.m22);
               A.mul (pd.getQ(), A);
               XA.A.set (A);
               XA.p.setZero();
            }
         }
         else if (X instanceof RigidTransform3d) {
            ((RigidTransform3d)X).set (RigidTransform3d.IDENTITY);
         }
      }

      public boolean isReflecting() {
         return false;
      }
   }

   public ConfinementRegion copy (
      int flags, Map<ModelComponent,ModelComponent> copyMap) {
      ConfinementRegion comp = (ConfinementRegion)super.copy (flags, copyMap);
      comp.myRenderMesh = null;
      return comp;
   }

   /**
    * Scales an interval by {@code s}, leaving infinite bounds unchanged.
    */
   protected static DoubleInterval scaleInterval (
      DoubleInterval rng, double s) {
      return new DoubleInterval (
         rng.getLowerBound()*s, rng.getUpperBound()*s);
   }
}
