/**
 * Copyright (c) 2014, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.geometry;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.Random;
import java.util.Collection;

import maspack.geometry.OBB.Method;
import maspack.matrix.Matrix3d;
import maspack.matrix.Point3d;
import maspack.matrix.RigidTransform3d;
import maspack.matrix.Vector2d;
import maspack.matrix.Vector3d;
import maspack.render.Renderer;
import maspack.render.RenderableUtils;
import maspack.render.GL.GLSupport;
import maspack.util.InternalErrorException;
//import maspack.util.ScanSupport;
import maspack.util.RandomGenerator;

public class OBBTree extends BVTree {
   private OBB root;

   // Build workspace for the Covariance method, valid only during build().
   // Element data is stored in flat arrays indexed by element number;
   // myIdxs is a permutation of element numbers that is partitioned in
   // place, so that each node corresponds to a contiguous range [lo,hi).
   private Boundable[] myElems;
   private double[] myCents;    // element centroids, 3 per element
   private double[] myCovs;     // element covariances, 6 per element
                                // (m00, m11, m22, m01, m02, m12)
   private double[] myWeights;  // element covariance weights (e.g., area)
   private Point3d[] myPnts;    // element points
   private int[] myPntStarts;   // start of each element's points in myPnts
   private int[] myIdxs;        // element permutation
   private int[] myUpperIdxs;   // partition workspace
   private int[] myLowerIdxs;   // partition workspace

   private Point3d meanCentroid = new Point3d();
   private Point3d tmpPnt = new Point3d();
   private Vector3d[] obbAxes = new Vector3d[3];

   public static int myDefaultMaxLeafElems = 2;
   public static Method myDefaultMethod = Method.Covariance;
   //public static Method myDefaultMethod = Method.ConvexHull;
   private Method myMethod = myDefaultMethod;

   /**
    * Returns the method used generate the OBBs within the tree
    */
   Method getMethod() {
      return myMethod;
   }

   /**
    * Sets the method used to generate the OBBs within the tree.
    * This setting will take effect upon to next call to build.
    *
    * @param method new method to be used to generate the OBBs
    */
   public void setMethod (Method method) {
      myMethod = method;
   }

   public OBB getRoot() {
      return root;
   }

   // DBG
   public boolean debug = false;

   public OBBTree() {
      for (int i = 0; i < 3; i++) {
         obbAxes[i] = new Vector3d();
      }
      setMaxLeafElements(myDefaultMaxLeafElems);
      setMethod(myDefaultMethod);
   }

   public OBBTree (
      MeshBase mesh, Method method, int maxLeafElems, double margin) {
      this();
      setMaxLeafElementsForMesh (mesh, maxLeafElems);
      setMarginForMesh (mesh, margin);
      setMethod (method);
      build (mesh);
      numberNodes (getRoot(), 0);
   }

   public OBBTree (
      MeshBase mesh, int maxLeafElems, double margin) {
      this (mesh, myDefaultMethod, maxLeafElems, margin);
   }
   public OBBTree (MeshBase mesh, Method method) {
      this(mesh, method, myDefaultMaxLeafElems, -1);
   }

   public OBBTree (MeshBase mesh, int maxLeafElems) {
      this(mesh, myDefaultMethod, maxLeafElems, -1);
   }

   public OBBTree (MeshBase mesh) {
      this(mesh, myDefaultMethod, myDefaultMaxLeafElems, -1);
   }

   static class ElemData {
      Point3d myCentroid;
      Boundable myElem;
      int myIdx;

      ElemData (Boundable e, int idx) {
         myCentroid = new Point3d();
         myElem = e;
         myIdx = idx;
      }         
   }

   private Boundable[] createElementArray (ElemData[] edata, int num) {
      Boundable[] elems = new Boundable[num];
      for (int i = 0; i < num; i++) {
         elems[i] = edata[i].myElem;
      }
      return elems;
   }
   
   public void build (Boundable[] elems, int num) {
      // XXX this is a hack to handle situations (like boxes) where
      // there is a small number of large faces, and so an OBB that
      // covers even two elements can be quite large. There should
      // be a better way to determine this.
      if (elems.length < 50) {
         setMaxLeafElements (1);
      }
      if (myMethod == Method.Covariance && num > 0) {
         buildUsingCovariance (elems, num);
      }
      else {
         ElemData[] elemData = new ElemData[num];
         for (int i = 0; i < num; i++) {
            ElemData edata = new ElemData (elems[i], i);
            elems[i].computeCentroid (edata.myCentroid);
            elemData[i] = edata;
         }
         root = computeOBBNode (elemData, num, null);
      }
   }

   /**
    * Builds the tree using the Covariance method. This gives the same
    * result as computeOBBNode(), but computes element centroids,
    * covariances and points once, instead of once per tree level, and
    * partitions elements in place.
    */
   private void buildUsingCovariance (Boundable[] elems, int num) {
      myElems = elems;
      myCents = new double[3*num];
      myCovs = new double[6*num];
      myWeights = new double[num];
      myPntStarts = new int[num+1];
      myIdxs = new int[num];
      myUpperIdxs = new int[num];
      myLowerIdxs = new int[num];
      Point3d cent = new Point3d();
      Matrix3d C = new Matrix3d();
      int npnts = 0;
      for (int i=0; i<num; i++) {
         Boundable elem = elems[i];
         double w = elem.computeCovariance (C);
         if (w < 0) {
            throw new IllegalArgumentException (
               "Cannot create OBB: boundable type "+elem.getClass()+
               " does not implement computeCovariance()");
         }
         int n = elem.numPoints();
         if (n <= 0) {
            throw new IllegalArgumentException (
               "Cannot create OBB: boundable type "+elem.getClass()+
               " does not contain any points");
         }
         elem.computeCentroid (cent);
         myCents[3*i  ] = cent.x;
         myCents[3*i+1] = cent.y;
         myCents[3*i+2] = cent.z;
         myCovs[6*i  ] = C.m00;
         myCovs[6*i+1] = C.m11;
         myCovs[6*i+2] = C.m22;
         myCovs[6*i+3] = C.m01;
         myCovs[6*i+4] = C.m02;
         myCovs[6*i+5] = C.m12;
         myWeights[i] = w;
         myPntStarts[i] = npnts;
         npnts += n;
         myIdxs[i] = i;
      }
      myPntStarts[num] = npnts;
      myPnts = new Point3d[npnts];
      for (int i=0; i<num; i++) {
         Boundable elem = elems[i];
         int k = myPntStarts[i];
         int n = myPntStarts[i+1]-k;
         for (int j=0; j<n; j++) {
            myPnts[k+j] = elem.getPoint (j);
         }
      }
      try {
         root = buildNode (0, num, null);
      }
      finally {
         myElems = null;
         myCents = null;
         myCovs = null;
         myWeights = null;
         myPnts = null;
         myPntStarts = null;
         myIdxs = null;
         myUpperIdxs = null;
         myLowerIdxs = null;
      }
   }

   /**
    * Sets the transform and bounds of an OBB for the elements myIdxs[lo,hi),
    * using the same computations as OBB.set() with the Covariance method.
    */
   private void setNodeUsingCovariance (OBB node, int lo, int hi) {
      Matrix3d C = new Matrix3d();
      Point3d cent = new Point3d();
      Point3d centElem = new Point3d();
      Point3d max = new Point3d (-INF, -INF, -INF);
      Point3d min = new Point3d (INF, INF, INF);

      // covariance and weighted centroid
      double[] covs = myCovs;
      double[] cents = myCents;
      double c00 = 0, c11 = 0, c22 = 0, c01 = 0, c02 = 0, c12 = 0;
      double size = 0;
      for (int i=lo; i<hi; i++) {
         int e = myIdxs[i];
         int k = 6*e;
         c00 += covs[k  ];
         c11 += covs[k+1];
         c22 += covs[k+2];
         c01 += covs[k+3];
         c02 += covs[k+4];
         c12 += covs[k+5];
         double w = myWeights[e];
         size += w;
         centElem.set (cents[3*e], cents[3*e+1], cents[3*e+2]);
         cent.scaledAdd (w, centElem);
      }
      C.m00 = c00;
      C.m11 = c11;
      C.m22 = c22;
      C.m01 = c01;
      C.m02 = c02;
      C.m12 = c12;
      C.m10 = c01;
      C.m20 = c02;
      C.m21 = c12;
      cent.scale (1.0/size);
      C.addScaledOuterProduct (-size, cent, cent);
      node.setTransform (C, cent);

      // bounds with respect to the OBB axes
      Point3d xpnt = new Point3d();
      RigidTransform3d X = node.myX;
      Point3d[] pnts = myPnts;
      for (int i=lo; i<hi; i++) {
         int e = myIdxs[i];
         for (int j=myPntStarts[e]; j<myPntStarts[e+1]; j++) {
            xpnt.inverseTransform (X, pnts[j]);
            xpnt.updateBounds (min, max);
         }
      }
      node.setWidthsAndCenter (min, max, myMargin);
   }

   /**
    * Recursively builds the node for elements myIdxs[lo,hi), using the same
    * splitting rules as computeOBBNode().
    */
   private OBB buildNode (int lo, int hi, OBB parent) {
      int num = hi-lo;
      OBB node = new OBB ();
      setNodeUsingCovariance (node, lo, hi);
      node.setParent (parent);
      node.getSortedAxes (obbAxes);

      if (num > myMaxLeafElements) { // subdivide the box
         double[] cents = myCents;
         int[] idxs = myIdxs;
         Point3d cent = new Point3d();
         meanCentroid.setZero();
         for (int i=lo; i<hi; i++) {
            int e = idxs[i];
            cent.set (cents[3*e], cents[3*e+1], cents[3*e+2]);
            meanCentroid.add (cent);
         }
         meanCentroid.scale (1 / (double)num);

         int[] upper = myUpperIdxs;
         int[] lower = myLowerIdxs;
         int numU = 0;
         int numL = 0;
         // start with long axis
         int axisIdx = 0;
         do {
            numU = 0;
            numL = 0;
            Vector3d axis = obbAxes[axisIdx];
            for (int i=lo; i<hi; i++) {
               int e = idxs[i];
               cent.set (cents[3*e], cents[3*e+1], cents[3*e+2]);
               tmpPnt.sub (cent, meanCentroid);
               if (axis.dot (tmpPnt) >= 0) {
                  upper[numU++] = e;
               }
               else {
                  lower[numL++] = e;
               }
            }
            axisIdx++;  // potentially move to next axis
         } while (axisIdx < 3 && (numL == 0 || numU == 0) );

         if (numU < num && numL < num) {
            System.arraycopy (upper, 0, idxs, lo, numU);
            System.arraycopy (lower, 0, idxs, lo+numU, numL);
            OBB nodeU = buildNode (lo, lo+numU, node);
            OBB nodeL = buildNode (lo+numU, hi, node);
            node.addChild (nodeL);
            node.addChild (nodeU);
            return node;
         }
      }
      Boundable[] elems = new Boundable[num];
      for (int i=lo; i<hi; i++) {
         elems[i-lo] = myElems[myIdxs[i]];
      }
      node.setElements (elems);
      return node;
   }

   private OBB computeOBBNode (
      ElemData[] edata, int num, OBB parent) {

      meanCentroid.setZero();

      for (int i = 0; i < num; i++) {
         meanCentroid.add (edata[i].myCentroid);
      }
      meanCentroid.scale (1 / (double)num);

      //OBB obb = new OBB (edata, num, myMargin);
      Boundable[] elems = createElementArray (edata, num);
      OBB node = new OBB ();
      node.set (elems, num, myMargin, myMethod);
      node.setParent (parent);
      node.getSortedAxes (obbAxes);

      if (num > myMaxLeafElements) { // subdivide the box
         
         ElemData[] elemsU = new ElemData[num];
         ElemData[] elemsL = new ElemData[num];
         int numU = 0;
         int numL = 0;

         // start with long axis
         int axisIdx = 0;
         do {
            
            numU = 0;
            numL = 0;
            Vector3d axis = obbAxes[axisIdx];
            for (int i = 0; i < num; i++) {
               //face.computeCentroid (elemCentroid);
               tmpPnt.sub (edata[i].myCentroid, meanCentroid);
               //tmpPnt.sub (elemCentroid, meanCentroid);
               if (axis.dot (tmpPnt) >= 0) {
                  elemsU[numU++] = edata[i];
               }
               else {
                  elemsL[numL++] = edata[i];
               }
            }
            axisIdx++;  // potentially move to next axis
         } while (axisIdx < 3 && (numL == 0 || numU == 0) );
            
         if (numU < num && numL < num) {
            // System.out.println ("numU=" + numU);
            OBB nodeU = computeOBBNode (elemsU, numU, node);
            // System.out.println ("numL=" + numL);
            OBB nodeL = computeOBBNode (elemsL, numL, node);

            node.addChild (nodeL);
            node.addChild (nodeU);
         }
         else {
            node.setElements (elems); // createElementArray (edata, num));
         }
      }
      else {
         node.setElements (elems); // createElementArray (edata, num));
      }
      return node;
   }

   public void recursiveRender (
      Renderer renderer, int flags, BVNode node, int level) {
      if (node.isLeaf()) {
         ((OBB)node).render (renderer, flags);
      }
      BVNode child;
      for (child = node.myFirstChild; child != null; child = child.myNext) {
         recursiveRender (renderer, flags, child, level + 1);
      }
   }

   public int recursiveDepth (BVNode node, int level) {
      if (node.isLeaf()) {
         return level;
      }
      else {
         int max = -1;
         BVNode child;
         for (child = node.myFirstChild; child != null; child = child.myNext) {
            int depth = recursiveDepth (child, level + 1);
            if (depth > max) {
               max = depth;
            }
         }
         return max;
      }
   }

   public int getDepth() {
      return recursiveDepth (root, 0);
   }

   public void render (Renderer renderer, int flags) {
      if (root != null) {
         renderer.pushModelMatrix();
         renderer.mulModelMatrix (myBvhToWorld);
         recursiveRender (renderer, flags, root, 0);
         renderer.popModelMatrix();
      }
   }

   public int numNodes() {
      return recursiveNumNodes (root);
   }

   public int recursiveNumNodes(BVNode node) {
      int num = 0;
      for (BVNode child = node.myFirstChild; child != null; child = child.myNext) {
         num += recursiveNumNodes (child);
      }
      return num + 1;
   }


   protected void updateRecursively (OBB node) {
      if (node.isLeaf()) {
         node.update (myMargin);
      }
      else {
         OBB child = (OBB)node.myFirstChild;
         while (child != null) {
            updateRecursively (child);
            child = (OBB)child.getNext();
         }
      }
   }

   public void update() {
      updateRecursively (getRoot());
   }

   /**
    * {@inheritDoc}
    */
   public BVTree.Type getType() {
      return BVTree.Type.OBB;
   }

}
