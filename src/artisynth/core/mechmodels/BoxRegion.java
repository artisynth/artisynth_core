/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package artisynth.core.mechmodels;

import maspack.geometry.GeometryTransformer;
import maspack.geometry.PolygonalMesh;
import maspack.geometry.Vertex3d;
import maspack.matrix.Matrix3d;
import maspack.matrix.Point3d;
import maspack.properties.PropertyList;
import maspack.util.DoubleInterval;

/**
 * Confinement region defined by a box in the local frame coordinates, with
 * limits given by intervals for each of the x, y and z coordinates. Any of
 * the limits may be infinite, in which case the box is unbounded in the
 * corresponding direction.
 */
public class BoxRegion extends ConfinementRegion {

   protected static final DoubleInterval DEFAULT_RANGE =
      new DoubleInterval (-0.5, 0.5);

   // lower and upper bounds for each coordinate
   protected double[] myLo = new double[] { -0.5, -0.5, -0.5 };
   protected double[] myHi = new double[] {  0.5,  0.5,  0.5 };

   public static PropertyList myProps =
      new PropertyList (BoxRegion.class, ConfinementRegion.class);

   static {
      myProps.add ("xRange", "range for the x coordinate", DEFAULT_RANGE);
      myProps.add ("yRange", "range for the y coordinate", DEFAULT_RANGE);
      myProps.add ("zRange", "range for the z coordinate", DEFAULT_RANGE);
   }

   public PropertyList getAllPropertyInfo() {
      return myProps;
   }

   public BoxRegion() {
      super();
   }

   /**
    * Creates an unnamed box region with specified widths, centered on the
    * origin of its frame.
    *
    * @param wx width along x
    * @param wy width along y
    * @param wz width along z
    */
   public BoxRegion (double wx, double wy, double wz) {
      this (null, wx, wy, wz);
   }

   /**
    * Creates a box region with specified widths, centered on the origin of
    * its frame.
    *
    * @param name name of the region
    * @param wx width along x
    * @param wy width along y
    * @param wz width along z
    */
   public BoxRegion (String name, double wx, double wy, double wz) {
      this();
      setName (name);
      setXRange (-wx/2, wx/2);
      setYRange (-wy/2, wy/2);
      setZRange (-wz/2, wz/2);
   }

   private DoubleInterval getRange (int i) {
      return new DoubleInterval (myLo[i], myHi[i]);
   }

   private void setRange (int i, DoubleInterval rng, String name) {
      checkInterval (rng, name);
      myLo[i] = rng.getLowerBound();
      myHi[i] = rng.getUpperBound();
      invalidateRenderMesh();
   }

   public DoubleInterval getXRange() {
      return getRange (0);
   }

   /**
    * Sets the range for the x coordinate. Either bound may be infinite.
    *
    * @param rng x coordinate range
    */
   public void setXRange (DoubleInterval rng) {
      setRange (0, rng, "xRange");
   }

   public void setXRange (double lo, double hi) {
      setXRange (new DoubleInterval (lo, hi));
   }

   public DoubleInterval getYRange() {
      return getRange (1);
   }

   /**
    * Sets the range for the y coordinate. Either bound may be infinite.
    *
    * @param rng y coordinate range
    */
   public void setYRange (DoubleInterval rng) {
      setRange (1, rng, "yRange");
   }

   public void setYRange (double lo, double hi) {
      setYRange (new DoubleInterval (lo, hi));
   }

   public DoubleInterval getZRange() {
      return getRange (2);
   }

   /**
    * Sets the range for the z coordinate. Either bound may be infinite.
    *
    * @param rng z coordinate range
    */
   public void setZRange (DoubleInterval rng) {
      setRange (2, rng, "zRange");
   }

   public void setZRange (double lo, double hi) {
      setZRange (new DoubleInterval (lo, hi));
   }

   /**
    * {@inheritDoc}
    */
   public boolean isInside (Point3d q) {
      for (int i=0; i<3; i++) {
         double x = q.get(i);
         if (x < myLo[i] || x > myHi[i]) {
            return false;
         }
      }
      return true;
   }

   /**
    * {@inheritDoc}
    */
   public double nearestBoundaryPoint (Point3d c, Matrix3d dcdq, Point3d q) {
      c.set (q);
      if (isInside (q)) {
         // nearest point lies on the nearest finite face
         double dmin = Double.POSITIVE_INFINITY;
         int imin = -1;
         double xmin = 0;
         for (int i=0; i<3; i++) {
            double x = q.get(i);
            if (x-myLo[i] < dmin) {
               dmin = x-myLo[i];
               imin = i;
               xmin = myLo[i];
            }
            if (myHi[i]-x < dmin) {
               dmin = myHi[i]-x;
               imin = i;
               xmin = myHi[i];
            }
         }
         if (imin == -1 || dmin == Double.POSITIVE_INFINITY) {
            // no finite faces
            return Double.NEGATIVE_INFINITY;
         }
         c.set (imin, xmin);
         if (dcdq != null) {
            dcdq.setIdentity();
            dcdq.set (imin, imin, 0);
         }
         return -dmin;
      }
      else {
         // nearest point is obtained by clamping
         if (dcdq != null) {
            dcdq.setZero();
         }
         double d2 = 0;
         for (int i=0; i<3; i++) {
            double x = q.get(i);
            if (x < myLo[i]) {
               c.set (i, myLo[i]);
               d2 += (x-myLo[i])*(x-myLo[i]);
            }
            else if (x > myHi[i]) {
               c.set (i, myHi[i]);
               d2 += (x-myHi[i])*(x-myHi[i]);
            }
            else if (dcdq != null) {
               dcdq.set (i, i, 1);
            }
         }
         return Math.sqrt (d2);
      }
   }

   protected double getAutoRenderSize() {
      double max = 0;
      for (int i=0; i<3; i++) {
         max = maxFiniteBound (max, myLo[i], myHi[i]);
      }
      return max;
   }

   protected PolygonalMesh createRenderMesh (double rsize) {
      double[] lo = new double[3];
      double[] hi = new double[3];
      for (int i=0; i<3; i++) {
         lo[i] = renderLower (myLo[i], myHi[i], rsize);
         hi[i] = renderUpper (myLo[i], myHi[i], rsize);
      }
      // Add a face for each finite bound, so that the mesh is left open in
      // unbounded directions.
      PolygonalMesh mesh = new PolygonalMesh();
      for (int i=0; i<3; i++) {
         int j = (i+1)%3;
         int k = (i+2)%3;
         for (int side=0; side<2; side++) {
            double x = (side == 0 ? myLo[i] : myHi[i]);
            if (Double.isInfinite (x)) {
               continue;
            }
            Vertex3d[] vtxs = new Vertex3d[4];
            double[][] jk = new double[][] {
               { lo[j], lo[k] }, { hi[j], lo[k] },
               { hi[j], hi[k] }, { lo[j], hi[k] } };
            for (int v=0; v<4; v++) {
               // order vertices so that face normals point outward
               int vv = (side == 0 ? 3-v : v);
               Point3d p = new Point3d();
               p.set (i, x);
               p.set (j, jk[vv][0]);
               p.set (k, jk[vv][1]);
               vtxs[v] = mesh.addVertex (p);
            }
            mesh.addFace (vtxs);
         }
      }
      return mesh;
   }

   public void scaleDistance (double s) {
      super.scaleDistance (s);
      for (int i=0; i<3; i++) {
         myLo[i] *= s;
         myHi[i] *= s;
      }
   }

   protected GeometryTransformer.Constrainer getTransformConstrainer() {
      return new AxisScalingConstrainer();
   }

   protected double[] getSizeParams() {
      return new double[] {
         myLo[0], myLo[1], myLo[2], myHi[0], myHi[1], myHi[2] };
   }

   protected void setSizeParams (double[] params) {
      for (int i=0; i<3; i++) {
         myLo[i] = params[i];
         myHi[i] = params[i+3];
      }
   }

   protected void scaleSize (double sx, double sy, double sz) {
      double[] s = new double[] { sx, sy, sz };
      for (int i=0; i<3; i++) {
         myLo[i] *= s[i];
         myHi[i] *= s[i];
      }
   }

   public BoxRegion copy (
      int flags, java.util.Map<artisynth.core.modelbase.ModelComponent,
      artisynth.core.modelbase.ModelComponent> copyMap) {
      BoxRegion comp = (BoxRegion)super.copy (flags, copyMap);
      comp.myLo = myLo.clone();
      comp.myHi = myHi.clone();
      return comp;
   }
}
