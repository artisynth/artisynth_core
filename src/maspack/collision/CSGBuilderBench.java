/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.collision;

import java.io.*;
import java.util.*;

import argparser.ArgParser;
import argparser.BooleanHolder;
import argparser.DoubleHolder;
import argparser.IntHolder;
import argparser.StringHolder;
import maspack.geometry.*;
import maspack.matrix.*;
import maspack.util.PathFinder;

/**
 * Benchmark for the CSG operations of {@link CSGBuilder}, based
 * on the molar mesh {@code maspack/geometry/sampleData/molar2.2.obj}. Test
 * inputs are generated randomly from a seed, so that runs are repeatable.
 * Two tests are provided:
 *
 * <dl>
 * <dt>pairs</dt> <dd>The molar (A) is combined with a randomly posed
 * partner (B), using the four operations A-B, B-A, A&amp;B and A|B (named D,
 * E, I and U). The partner types are {@code self} (another molar), {@code
 * sheet} (a 2 x 2 x 0.05 box) and {@code torus}. Each result is checked for
 * existence, closedness and manifoldness, and the volume identities
 * vol(D)+vol(I) = vol(A), vol(E)+vol(I) = vol(B) and vol(U) = vol(A) +
 * vol(B) - vol(I) are checked relative to vol(A).</dd>
 *
 * <dt>cascade</dt> <dd>Starting with the molar, each step combines the
 * previous result with a randomly posed tool. The cascade types are {@code
 * mixed} (random tools; mostly differences), {@code repeat} (later steps
 * repeat earlier tools with their poses perturbed by between 0 and 1e-6) and
 * {@code slice} (differences with thin sheets parallel to a fixed plane,
 * offset on a grid so that faces often coincide with earlier ones). Each
 * step is checked as for pairs, with the volume identity computed using a
 * side operation. A cascade stops at the first failed or empty step.</dd>
 * </dl>
 *
 * Results are also checked for ill-conditioned (bad) triangles, whose
 * minimum altitude is less than {@code -diagTol}, and for sheet triangles,
 * which have an opposite-facing triangle within {@code -diagTol} of their
 * centroid. Timings include only the main operations, and are taken after
 * {@code -warmup} untimed passes. With {@code -profile}, the time of the
 * timed pass is broken down by CSG phase using {@link CsgProfiler}.
 *
 * <p>Inputs can be written (using {@code -writeInputs}) in a form that can be
 * read by other CSG implementations, whose results can then be evaluated
 * with the same checks (using {@code -evalDir}) and used as a volume
 * reference (using {@code -ref}). Input files are {@code <case>_A.obj} and
 * {@code <case>_B.obj} for pairs (with case names listed in {@code
 * cases.txt}), and {@code <seq>/tool<k>.obj} and {@code <seq>/ops.txt} (with
 * lines "k op note") for cascades (with sequence names listed in {@code
 * seqs.txt}). Output files are {@code <case>_<op>.obj} for pairs, and
 * {@code <seq>/step<k>.obj} and {@code <seq>/steps.txt} (with lines "k op
 * status ntri vol ident time") for cascades.
 */
public class CSGBuilderBench {

   static final String[] PAIR_TYPES = { "self", "sheet", "torus" };
   static final String[] CASCADE_TYPES = { "mixed", "repeat", "slice" };
   static final String[] PAIR_OPS = { "D", "E", "I", "U" };

   static StringHolder myTest = new StringHolder ("pairs");
   static StringHolder myTypes = new StringHolder (null);
   static IntHolder myNum = new IntHolder (-1);
   static IntHolder mySteps = new IntHolder (15);
   static IntHolder mySeed = new IntHolder (-1);
   static DoubleHolder myRecon = new DoubleHolder (1e-7);
   static StringHolder myPrebuild = new StringHolder ("tool");
   static DoubleHolder myDiagTol = new DoubleHolder (1e-7);
   static BooleanHolder myNoDiag = new BooleanHolder (false);
   static IntHolder myWarmup = new IntHolder (1);
   static StringHolder myWriteInputs = new StringHolder (null);
   static StringHolder myWriteOutputs = new StringHolder (null);
   static StringHolder myEvalDir = new StringHolder (null);
   static StringHolder myRef = new StringHolder (null);
   static BooleanHolder myVerbose = new BooleanHolder (false);
   static BooleanHolder myProfile = new BooleanHolder (false);
   static StringHolder myBvh = new StringHolder ("aabb");

   /**
    * Returns the tree type given by -bvh.
    */
   static BVTree.Type bvhType() {
      return myBvh.value.equals ("aabb") ? BVTree.Type.AABB : BVTree.Type.OBB;
   }

   /**
    * Sets a mesh's tree type according to -bvh, matching the type used by
    * the builder, so that the mesh's (prebuilt) tree is used. Does
    * nothing if already set, so existing trees are kept.
    */
   static void setBvhType (PolygonalMesh mesh) {
      if (mesh != null) {
         mesh.setDefaultBVTreeType (bvhType());
      }
   }

   PolygonalMesh myMolar;
   double myMolarVolume;

   CSGBuilderBench() throws IOException {
      myMolar = loadMolar();
      myMolarVolume = myMolar.computeVolume();
   }

   static PolygonalMesh loadMolar() throws IOException {
      return new PolygonalMesh (
         new File (
            PathFinder.getSourceRelativePath (
               PolygonalMesh.class, "sampleData/molar2.2.obj")));
   }

   static double volume (PolygonalMesh mesh) {
      return mesh.numFaces() == 0 ? 0 : mesh.computeVolume();
   }

   static RigidTransform3d randomPose (Random rand, double offset) {
      RigidTransform3d X = new RigidTransform3d();
      Quaternion q = new Quaternion (
         rand.nextGaussian(), rand.nextGaussian(),
         rand.nextGaussian(), rand.nextGaussian());
      q.normalize();
      X.R.set (q);
      X.p.set (offset*(2*rand.nextDouble()-1), offset*(2*rand.nextDouble()-1),
               offset*(2*rand.nextDouble()-1));
      return X;
   }

   static Vector3d randomUnit (Random rand) {
      Vector3d u = new Vector3d (
         rand.nextGaussian(), rand.nextGaussian(), rand.nextGaussian());
      u.normalize();
      return u;
   }

   /**
    * Returns true if the surfaces of A and B intersect.
    */
   static boolean overlaps (PolygonalMesh A, PolygonalMesh B) {
      return new SurfaceMeshIntersector().findContours (A, B).size() > 0;
   }

   /**
    * Applies a CSG operation (D, E, I or U). Error output from the
    * builder is suppressed.
    */
   static PolygonalMesh doOp (
      String op, PolygonalMesh A, PolygonalMesh B, double recon) {
      setBvhType (A);
      setBvhType (B);
      CSGBuilder csg = new CSGBuilder();
      csg.setReconditionTol (recon);
      csg.setBVTreeType (bvhType());
      PrintStream err = System.err;
      PolygonalMesh res = null;
      try {
         System.setErr (new PrintStream (new ByteArrayOutputStream()));
         switch (op) {
            case "D": res = csg.subtract (A, B); break;
            case "E": res = csg.subtract (B, A); break;
            case "I": res = csg.intersect (A, B); break;
            case "U": res = csg.union (A, B); break;
            default:
               throw new IllegalArgumentException ("Unknown op " + op);
         }
      }
      finally {
         System.setErr (err);
      }
      setBvhType (res);
      return res;
   }

   static String[] selectedTypes (String[] all) {
      if (myTypes.value == null) {
         return all;
      }
      String[] types = myTypes.value.split (",");
      for (String t : types) {
         if (!Arrays.asList(all).contains (t)) {
            throw new IllegalArgumentException (
               "Unknown type '"+t+"'; expected one of "+Arrays.toString(all));
         }
      }
      return types;
   }

   static void writeMesh (PolygonalMesh mesh, File file) throws IOException {
      mesh.write (file, "%.17g", false);
   }

   static PolygonalMesh readMeshIfExists (File file) throws IOException {
      return file.exists() ? new PolygonalMesh (file) : null;
   }

   // ------------------------------------------------------------------
   // Bad and sheet triangle counts
   // ------------------------------------------------------------------

   static double altitude (Face f) {
      return CSGBuilder.altitude (f);
   }

   /**
    * Returns the number of bad triangles (minimum altitude {@code < tol})
    * and sheet triangles (well-conditioned triangles with an
    * opposite-facing well-conditioned triangle within {@code tol} of their
    * centroid).
    */
   static int[] badAndSheetCounts (PolygonalMesh mesh, double tol) {
      return CSGBuilder.badAndSheetCounts (mesh, tol);
   }

   // ------------------------------------------------------------------
   // Pairs test
   // ------------------------------------------------------------------

   static class PairCase {
      String name;
      String type;
      PolygonalMesh A;
      PolygonalMesh B;
      PolygonalMesh[] results = new PolygonalMesh[4];
      double time;

      PairCase (String name, String type, PolygonalMesh A, PolygonalMesh B) {
         this.name = name;
         this.type = type;
         this.A = A;
         this.B = B;
      }
   }

   static PolygonalMesh pairPartner (String type) throws IOException {
      switch (type) {
         case "self": return loadMolar();
         case "sheet": return MeshFactory.createBox (
            2, 2, 0.05, new Point3d(), 16, 16, 1);
         case "torus": return MeshFactory.createTorus (0.7, 0.15, 36, 8);
      }
      throw new IllegalArgumentException (type);
   }

   /**
    * Generates num overlapping pose pairs for each pair type. All types are
    * generated, from a single random sequence, so that cases do not depend
    * on the selected types.
    */
   ArrayList<PairCase> generatePairs (int num, long seed) throws IOException {
      Random rand = new Random (seed);
      ArrayList<PairCase> cases = new ArrayList<>();
      for (String type : PAIR_TYPES) {
         for (int i=0; i<num; ) {
            PolygonalMesh B = pairPartner (type);
            double offset = type.equals ("self") ? 0.6 : 0.5;
            B.transform (randomPose (rand, offset));
            if (overlaps (myMolar, B)) {
               cases.add (new PairCase (type+i, type, myMolar, B));
               i++;
            }
         }
      }
      return cases;
   }

   void runPairs() throws IOException {
      int num = myNum.value >= 0 ? myNum.value : 200;
      long seed = mySeed.value >= 0 ? mySeed.value : 2;
      List<String> types = Arrays.asList (selectedTypes (PAIR_TYPES));
      ArrayList<PairCase> cases = new ArrayList<>();
      for (PairCase pc : generatePairs (num, seed)) {
         if (types.contains (pc.type)) {
            cases.add (pc);
         }
      }
      if (myWriteInputs.value != null) {
         File dir = new File (myWriteInputs.value);
         dir.mkdirs();
         PrintWriter pw = new PrintWriter (new File (dir, "cases.txt"));
         for (PairCase pc : cases) {
            writeMesh (pc.A, new File (dir, pc.name+"_A.obj"));
            writeMesh (pc.B, new File (dir, pc.name+"_B.obj"));
            pw.println (pc.name);
         }
         pw.close();
      }
      boolean timed = (myEvalDir.value == null);
      if (myEvalDir.value != null) {
         File dir = new File (myEvalDir.value);
         for (PairCase pc : cases) {
            for (int op=0; op<4; op++) {
               pc.results[op] = readMeshIfExists (
                  new File (dir, pc.name+"_"+PAIR_OPS[op]+".obj"));
            }
         }
      }
      else {
         for (int pass=0; pass<=myWarmup.value; pass++) {
            startProfilePass (pass);
            for (PairCase pc : cases) {
               pc.time = 0;
               for (int op=0; op<4; op++) {
                  PolygonalMesh res = null;
                  long t0 = System.nanoTime();
                  try {
                     res = doOp (PAIR_OPS[op], pc.A, pc.B, myRecon.value);
                  }
                  catch (Throwable e) {
                     if (pass == myWarmup.value && myVerbose.value) {
                        System.out.println (
                           "  exception "+pc.name+"_"+PAIR_OPS[op]+": "+e);
                     }
                  }
                  pc.time += (System.nanoTime()-t0)/1e9;
                  pc.results[op] = res;
               }
            }
         }
      }
      if (myWriteOutputs.value != null) {
         File dir = new File (myWriteOutputs.value);
         dir.mkdirs();
         for (PairCase pc : cases) {
            for (int op=0; op<4; op++) {
               File file = new File (dir, pc.name+"_"+PAIR_OPS[op]+".obj");
               if (pc.results[op] != null) {
                  writeMesh (pc.results[op], file);
               }
               else {
                  file.delete();
               }
            }
         }
      }
      if (myProfile.value && timed) {
         double total = 0;
         for (PairCase pc : cases) {
            total += pc.time;
         }
         System.out.print (
            CsgProfiler.report ("profile, pairs", total, 4*cases.size()));
      }
      evalPairs (cases, types, timed);
   }

   /**
    * Enables profiling and clears it at the start of the timed pass.
    */
   static void startProfilePass (int pass) {
      if (myProfile.value) {
         CsgProfiler.enabled = true;
         if (pass == myWarmup.value) {
            CsgProfiler.reset();
         }
      }
   }

   void evalPairs (
      ArrayList<PairCase> cases, List<String> types, boolean timed)
      throws IOException {

      File refDir = myRef.value != null ? new File (myRef.value) : null;
      // per type: cases, failed cases, failed ops, bad, sheet, tris, time,
      // max ok identity error, max volume difference from reference
      LinkedHashMap<String,double[]> stats = new LinkedHashMap<>();
      for (String type : types) {
         stats.put (type, new double[9]);
      }
      LinkedHashMap<String,ArrayList<String>> failures = new LinkedHashMap<>();
      for (PairCase pc : cases) {
         double[] st = stats.get (pc.type);
         st[0]++;
         st[6] += pc.time;
         double va = volume (pc.A);
         double vb = volume (pc.B);
         double[] vols = new double[4];
         StringBuilder problems = new StringBuilder();
         int nbad = 0, nsheet = 0;
         for (int op=0; op<4; op++) {
            PolygonalMesh R = pc.results[op];
            if (R == null) {
               problems.append (" "+PAIR_OPS[op]+":missing");
               vols[op] = Double.NaN;
               st[2]++;
               continue;
            }
            vols[op] = volume (R);
            st[5] += R.numFaces();
            if (R.numFaces() == 0) {
               continue;
            }
            boolean closed = R.isClosed();
            boolean manifold = R.isManifold();
            if (!closed || !manifold) {
               problems.append (
                  " "+PAIR_OPS[op]+":"+(closed ? "" : "open")+
                  (manifold ? "" : "nonman"));
               st[2]++;
            }
            if (!myNoDiag.value) {
               int[] cnts = badAndSheetCounts (R, myDiagTol.value);
               nbad += cnts[0];
               nsheet += cnts[1];
            }
            if (refDir != null) {
               PolygonalMesh ref = readMeshIfExists (
                  new File (refDir, pc.name+"_"+PAIR_OPS[op]+".obj"));
               if (ref != null && (ref.numFaces() == 0 || ref.isClosed())) {
                  st[8] = Math.max (st[8], Math.abs (vols[op]-volume (ref)));
               }
            }
         }
         st[3] += nbad;
         st[4] += nsheet;
         double e1 = (vols[0]+vols[2]-va)/va;
         double e2 = (vols[1]+vols[2]-vb)/va;
         double e3 = (vols[3]-va-vb+vols[2])/va;
         double emax = Math.max (
            Math.abs(e1), Math.max (Math.abs(e2), Math.abs(e3)));
         if (!Double.isNaN (emax)) {
            if (emax > 1e-6) {
               problems.append (String.format (" ident=%.2e", emax));
            }
            else {
               st[7] = Math.max (st[7], emax);
            }
         }
         boolean ok = (problems.length() == 0);
         if (!ok) {
            st[1]++;
            failures.computeIfAbsent (
               pc.type, t -> new ArrayList<>()).add (pc.name+problems);
         }
         if (myVerbose.value) {
            System.out.printf (
               "%-10s %s vols=%.15g,%.15g,%.15g,%.15g bad=%d sheet=%d%s\n",
               pc.name, ok ? "ok  " : "FAIL", vols[0], vols[1], vols[2],
               vols[3], nbad, nsheet, problems);
         }
      }
      System.out.println (
         "pairs: " + (myEvalDir.value != null ?
                      "evaluating "+myEvalDir.value : "recon "+myRecon.value));
      double[] tot = new double[9];
      for (String type : stats.keySet()) {
         double[] st = stats.get (type);
         printPairStats (type, st, timed, refDir != null);
         for (int k=0; k<9; k++) {
            tot[k] = (k >= 7 ? Math.max (tot[k], st[k]) : tot[k] + st[k]);
         }
      }
      if (stats.size() > 1) {
         printPairStats ("all", tot, timed, refDir != null);
      }
      for (String type : failures.keySet()) {
         System.out.println ("failures " + type + ":");
         for (String f : failures.get (type)) {
            System.out.println ("  " + f);
         }
      }
   }

   void printPairStats (
      String type, double[] st, boolean timed, boolean hasRef) {
      int ncases = (int)st[0];
      System.out.printf (
         "  %-6s cases %4d  failed %3d (ops %3d)  bad %6d  sheet %6d  " +
         "mean tris/op %6.0f  max ident %.1e",
         type, ncases, (int)st[1], (int)st[2], (int)st[3], (int)st[4],
         ncases > 0 ? st[5]/(4*ncases) : 0, st[7]);
      if (hasRef) {
         System.out.printf ("  max |dvol| vs ref %.1e", st[8]);
      }
      if (timed) {
         System.out.printf ("  time %.3f s", st[6]);
      }
      System.out.println ("");
   }

   // ------------------------------------------------------------------
   // Cascade test
   // ------------------------------------------------------------------

   static class ToolSpec {
      String kind;
      RigidTransform3d X;

      ToolSpec (String kind, RigidTransform3d X) {
         this.kind = kind;
         this.X = X;
      }
   }

   static class Step {
      String op;
      String note;
      PolygonalMesh tool;
      // results
      PolygonalMesh result;
      String status;
      int ntri;
      double vol = Double.NaN;
      double ident = Double.NaN;
      double time;

      Step (String op, String note, PolygonalMesh tool) {
         this.op = op;
         this.note = note;
         this.tool = tool;
      }
   }

   static class Cascade {
      String name;
      String type;
      ArrayList<Step> steps = new ArrayList<>();
      int numDone; // number of steps with results

      Cascade (String name, String type) {
         this.name = name;
         this.type = type;
      }
   }

   static PolygonalMesh makeTool (String kind) throws IOException {
      switch (kind) {
         case "torus": return MeshFactory.createTorus (0.5, 0.12, 28, 8);
         case "sheet": return MeshFactory.createBox (
            2, 2, 0.05, new Point3d(), 16, 16, 1);
         case "bigsheet": return MeshFactory.createBox (
            3, 3, 0.05, new Point3d(), 24, 24, 1);
         case "box": return MeshFactory.createBox (
            0.6, 0.5, 0.4, new Point3d(), 5, 4, 3);
         case "bigbox": return MeshFactory.createBox (
            1.3, 1.3, 1.3, new Point3d(), 10, 10, 10);
         case "cylinder": return MeshFactory.createCylinder (
            0.15, 1.6, 8, 1, 12);
         case "molar": {
            PolygonalMesh mesh = loadMolar();
            mesh.scale (0.5);
            return mesh;
         }
      }
      throw new IllegalArgumentException (kind);
   }

   static PolygonalMesh makeTool (ToolSpec spec) throws IOException {
      PolygonalMesh mesh = makeTool (spec.kind);
      mesh.transform (spec.X);
      return mesh;
   }

   /**
    * Random step of a mixed cascade: a D (70%), U (20%), or I (10%, with a
    * large box) operation with a tool that overlaps the molar.
    */
   ToolSpec mixedStep (Random rand, boolean donly, String[] op)
      throws IOException {
      String[] kinds = { "torus", "sheet", "box", "cylinder", "molar" };
      double r = rand.nextDouble();
      op[0] = donly || r < 0.7 ? "D" : (r < 0.9 ? "U" : "I");
      while (true) {
         ToolSpec spec;
         if (op[0].equals ("I")) {
            spec = new ToolSpec ("bigbox", randomPose (rand, 0.3));
         }
         else {
            spec = new ToolSpec (
               kinds[rand.nextInt (kinds.length)], randomPose (rand, 0.5));
         }
         if (overlaps (myMolar, makeTool (spec))) {
            return spec;
         }
      }
   }

   /**
    * Generates num cascades of a given type, each with nsteps steps, using
    * a random sequence that depends only on the seed and type.
    */
   ArrayList<Cascade> generateCascades (
      String type, int num, int nsteps, long seed) throws IOException {
      Random rand = new Random (seed);
      double[] deltas = { 0, 1e-12, 1e-10, 1e-8, 1e-6 };
      ArrayList<Cascade> cascades = new ArrayList<>();
      for (int s=0; s<num; s++) {
         Cascade casc = new Cascade (type+s, type);
         ArrayList<ToolSpec> specs = new ArrayList<>();
         Vector3d nrm = randomUnit (rand);
         RigidTransform3d sliceX = new RigidTransform3d();
         sliceX.R.setZDirection (nrm);
         // random in-plane rotation, so sheet edges vary between sequences
         sliceX.R.mulRotZ (2*Math.PI*rand.nextDouble());
         for (int k=0; k<nsteps; k++) {
            ToolSpec spec;
            String[] op = new String[1];
            String note;
            if (type.equals ("mixed")) {
               spec = mixedStep (rand, /*donly=*/false, op);
               note = spec.kind;
            }
            else if (type.equals ("repeat")) {
               if (k < 5) {
                  spec = mixedStep (rand, /*donly=*/true, op);
                  note = spec.kind;
               }
               else {
                  int j = rand.nextInt (specs.size());
                  ToolSpec base = specs.get (j);
                  double delta = deltas[rand.nextInt (deltas.length)];
                  RigidTransform3d X = new RigidTransform3d (base.X);
                  if (delta > 0) {
                     RotationMatrix3d dR = new RotationMatrix3d (
                        new AxisAngle (randomUnit (rand), delta));
                     X.R.mul (dR, X.R);
                     Vector3d dp = randomUnit (rand);
                     X.p.scaledAdd (delta, dp);
                  }
                  spec = new ToolSpec (base.kind, X);
                  op[0] = casc.steps.get(j).op;
                  note = base.kind + " repeat" + j + " delta=" + delta;
               }
            }
            else { // slice
               while (true) {
                  int g = rand.nextInt (41) - 20;
                  RigidTransform3d X = new RigidTransform3d (sliceX);
                  X.p.scale (0.025*g, nrm);
                  spec = new ToolSpec ("bigsheet", X);
                  note = "offset=" + (0.025*g);
                  if (overlaps (myMolar, makeTool (spec))) {
                     break;
                  }
               }
               op[0] = "D";
            }
            specs.add (spec);
            casc.steps.add (new Step (op[0], note, makeTool (spec)));
         }
         cascades.add (casc);
      }
      return cascades;
   }

   /**
    * Runs one cascade, setting the results of each step.
    */
   double runCascade (Cascade casc) {
      PolygonalMesh A = myMolar;
      double ttot = 0;
      casc.numDone = 0;
      for (Step step : casc.steps) {
         // copy the tool so that its BVH is built afresh, as for A
         PolygonalMesh B = step.tool.copy();
         setBvhType (B);
         PolygonalMesh res = null, side = null;
         step.time = 0;
         step.status = "ok";
         try {
            // exclude BVH construction from the timing
            if (myPrebuild.value.equals ("all")) {
               A.getBVTree();
            }
            if (!myPrebuild.value.equals ("none")) {
               B.getBVTree();
            }
            long t0 = System.nanoTime();
            res = doOp (step.op, A, B, myRecon.value);
            step.time = (System.nanoTime()-t0)/1e9;
            // side op for the identity check, excluded from the profile
            long[][] prof = CsgProfiler.save();
            side = doOp (step.op.equals ("I") ? "D" : "I", A, B, myRecon.value);
            CsgProfiler.restore (prof);
         }
         catch (Throwable e) {
            if (myVerbose.value) {
               System.out.println (
                  "  exception "+casc.name+" step "+casc.numDone+": "+e);
            }
         }
         ttot += step.time;
         step.result = res;
         casc.numDone++;
         if (res == null || side == null) {
            step.status = "exception";
            break;
         }
         step.ntri = res.numFaces();
         step.vol = volume (res);
         double va = volume (A);
         double vb = volume (B);
         double vs = volume (side);
         switch (step.op) {
            case "D": step.ident = step.vol + vs - va; break;
            case "I": step.ident = vs + step.vol - va; break;
            default: step.ident = step.vol - va - vb + vs; break;
         }
         step.ident /= myMolarVolume;
         if (step.ntri > 0 && !res.isClosed()) {
            step.status = "open";
         }
         else if (step.ntri > 0 && !res.isManifold()) {
            step.status = "nonman";
         }
         else if (Math.abs (step.ident) > 1e-6) {
            step.status = "ident";
         }
         else if (step.ntri == 0) {
            step.status = "empty";
         }
         if (!step.status.equals ("ok")) {
            break;
         }
         A = res;
      }
      return ttot;
   }

   static ArrayList<String[]> readSteps (File file) throws IOException {
      ArrayList<String[]> lines = new ArrayList<>();
      if (file.exists()) {
         BufferedReader rd = new BufferedReader (new FileReader (file));
         String line;
         while ((line = rd.readLine()) != null) {
            lines.add (line.trim().split ("\\s+"));
         }
         rd.close();
      }
      return lines;
   }

   /**
    * Loads cascade results (steps.txt and step meshes) from a directory.
    */
   static void loadCascade (Cascade casc, File dir) throws IOException {
      File sd = new File (dir, casc.name);
      ArrayList<String[]> lines = readSteps (new File (sd, "steps.txt"));
      casc.numDone = Math.min (lines.size(), casc.steps.size());
      for (int k=0; k<casc.numDone; k++) {
         String[] s = lines.get(k);
         Step step = casc.steps.get(k);
         step.status = s[2];
         step.ntri = Integer.parseInt (s[3]);
         step.vol = Double.parseDouble (s[4]);
         step.ident = Double.parseDouble (s[5]);
         step.time = Double.parseDouble (s[6]);
         step.result = readMeshIfExists (new File (sd, "step"+k+".obj"));
      }
   }

   void runCascades() throws IOException {
      int num = myNum.value >= 0 ? myNum.value : 30;
      long seed = mySeed.value >= 0 ? mySeed.value : 7;
      if (!Arrays.asList("none","tool","all").contains (myPrebuild.value)) {
         throw new IllegalArgumentException (
            "-prebuild must be none, tool or all");
      }
      String[] types = selectedTypes (CASCADE_TYPES);
      ArrayList<Cascade> cascades = new ArrayList<>();
      for (String type : types) {
         cascades.addAll (
            generateCascades (type, num, mySteps.value, seed));
      }
      if (myWriteInputs.value != null) {
         File dir = new File (myWriteInputs.value);
         dir.mkdirs();
         PrintWriter sw = new PrintWriter (new File (dir, "seqs.txt"));
         for (Cascade casc : cascades) {
            File sd = new File (dir, casc.name);
            sd.mkdirs();
            PrintWriter pw = new PrintWriter (new File (sd, "ops.txt"));
            for (int k=0; k<casc.steps.size(); k++) {
               Step step = casc.steps.get(k);
               writeMesh (step.tool, new File (sd, "tool"+k+".obj"));
               pw.println (k + " " + step.op + " " + step.note);
            }
            pw.close();
            sw.println (casc.name);
         }
         sw.close();
      }
      boolean timed = (myEvalDir.value == null);
      if (myEvalDir.value != null) {
         for (Cascade casc : cascades) {
            loadCascade (casc, new File (myEvalDir.value));
         }
      }
      else {
         double total = 0;
         int nops = 0;
         for (int pass=0; pass<=myWarmup.value; pass++) {
            startProfilePass (pass);
            total = 0;
            nops = 0;
            for (Cascade casc : cascades) {
               total += runCascade (casc);
               nops += casc.numDone;
            }
         }
         if (myProfile.value) {
            System.out.print (
               CsgProfiler.report ("profile, cascade main ops", total, nops));
         }
      }
      if (myWriteOutputs.value != null) {
         File dir = new File (myWriteOutputs.value);
         for (Cascade casc : cascades) {
            File sd = new File (dir, casc.name);
            sd.mkdirs();
            for (File f : sd.listFiles()) {
               f.delete();
            }
            PrintWriter pw = new PrintWriter (new File (sd, "steps.txt"));
            for (int k=0; k<casc.numDone; k++) {
               Step step = casc.steps.get(k);
               pw.printf ("%d %s %s %d %.17g %.3e %.6f\n", k, step.op,
                          step.status, step.ntri, step.vol, step.ident,
                          step.time);
               if (step.result != null) {
                  writeMesh (step.result, new File (sd, "step"+k+".obj"));
               }
            }
            pw.close();
         }
      }
      evalCascades (cascades, types, timed);
   }

   void evalCascades (
      ArrayList<Cascade> cascades, String[] types, boolean timed)
      throws IOException {

      File refDir = myRef.value != null ? new File (myRef.value) : null;
      // per type: cascades, complete, steps done, tris, bad, sheet, time,
      // max volume difference from reference, final tris, num final
      LinkedHashMap<String,double[]> stats = new LinkedHashMap<>();
      for (String type : types) {
         stats.put (type, new double[10]);
      }
      LinkedHashMap<String,ArrayList<String>> failures = new LinkedHashMap<>();
      for (Cascade casc : cascades) {
         double[] st = stats.get (casc.type);
         st[0]++;
         ArrayList<String[]> ref = null;
         if (refDir != null) {
            ref = readSteps (
               new File (new File (refDir, casc.name), "steps.txt"));
         }
         boolean complete = (casc.numDone > 0);
         int nbad = 0, nsheet = 0;
         for (int k=0; k<casc.numDone; k++) {
            Step step = casc.steps.get(k);
            st[6] += step.time;
            boolean ok = step.status.equals ("ok");
            boolean empty = step.status.equals ("empty");
            if (!ok && !empty) {
               complete = false;
               failures.computeIfAbsent (
                  casc.type, t -> new ArrayList<>()).add (
                     casc.name+":"+k+":"+step.status);
               break;
            }
            st[2]++;
            st[3] += step.ntri;
            if (ref != null && k < ref.size() && ref.get(k)[2].equals ("ok")) {
               st[7] = Math.max (
                  st[7], Math.abs (step.vol-Double.parseDouble (ref.get(k)[4])));
            }
            if (!myNoDiag.value && step.result != null && step.ntri > 0) {
               int[] cnts = badAndSheetCounts (step.result, myDiagTol.value);
               nbad += cnts[0];
               nsheet += cnts[1];
            }
            if (k == casc.steps.size()-1 || empty) {
               st[8] += step.ntri;
               st[9]++;
            }
         }
         if (complete) {
            st[1]++;
         }
         st[4] += nbad;
         st[5] += nsheet;
         if (myVerbose.value) {
            System.out.printf (
               "%-10s %s steps %d bad=%d sheet=%d\n", casc.name,
               complete ? "ok  " : "FAIL", casc.numDone, nbad, nsheet);
         }
      }
      System.out.println (
         "cascades: " + (myEvalDir.value != null ?
                         "evaluating "+myEvalDir.value :
                         "recon "+myRecon.value+", prebuild "+myPrebuild.value));
      for (String type : stats.keySet()) {
         double[] st = stats.get (type);
         System.out.printf (
            "  %-6s complete %3d/%3d  bad %6d  sheet %6d  " +
            "mean tris/step %6.0f  final tris %6.0f",
            type, (int)st[1], (int)st[0], (int)st[4], (int)st[5],
            st[2] > 0 ? st[3]/st[2] : 0, st[9] > 0 ? st[8]/st[9] : 0);
         if (refDir != null) {
            System.out.printf ("  max |dvol| vs ref %.1e", st[7]);
         }
         if (timed) {
            System.out.printf ("  time %.3f s", st[6]);
         }
         System.out.println ("");
      }
      for (String type : failures.keySet()) {
         System.out.println ("failures " + type + ": " + failures.get (type));
      }
   }

   public static void main (String[] args) {
      ArgParser parser = new ArgParser (
         "java maspack.collision.CSGBuilderBench [options]");
      parser.addOption (
         "-test %s #pairs or cascade", myTest);
      parser.addOption (
         "-types %s #comma-separated types (pairs: self,sheet,torus; " +
         "cascade: mixed,repeat,slice). Default: all", myTypes);
      parser.addOption (
         "-num %d #cases per type for pairs (default 200), or cascades per "+
         "type (default 30)", myNum);
      parser.addOption (
         "-steps %d #steps per cascade", mySteps);
      parser.addOption (
         "-seed %d #random seed (default 2 for pairs, 7 for cascades)", mySeed);
      parser.addOption (
         "-recon %f #relative reconditioning tolerance (0 disables)", myRecon);
      parser.addOption (
         "-prebuild %s #cascade BVHs built outside the timer: none, tool "+
         "or all", myPrebuild);
      parser.addOption (
         "-diagTol %f #absolute tolerance for bad and sheet triangles",
         myDiagTol);
      parser.addOption (
         "-noDiag %v #skip bad and sheet triangle counts", myNoDiag);
      parser.addOption (
         "-warmup %d #number of untimed warmup passes", myWarmup);
      parser.addOption (
         "-writeInputs %s #directory to write input meshes to", myWriteInputs);
      parser.addOption (
         "-writeOutputs %s #directory to write results to", myWriteOutputs);
      parser.addOption (
         "-evalDir %s #evaluate results in this directory instead of "+
         "computing them", myEvalDir);
      parser.addOption (
         "-ref %s #directory of reference results for volume comparison",
         myRef);
      parser.addOption (
         "-verbose %v #print results for each case or cascade", myVerbose);
      parser.addOption (
         "-profile %v #print a CSG phase profile of the timed pass", myProfile);
      parser.addOption (
         "-bvh %s #bounding volume trees: obb or aabb", myBvh);

      String[] unmatched = parser.matchAllArgs (args, 0, 0);
      if (unmatched != null) {
         System.out.println (
            "Unmatched arguments (run with -help to see options):");
         for (String arg : unmatched) {
            System.out.println ("  "+arg);
         }
         System.exit (1);
      }
      try {
         CSGBuilderBench bench = new CSGBuilderBench();
         if (myTest.value.equals ("pairs")) {
            bench.runPairs();
         }
         else if (myTest.value.equals ("cascade")) {
            bench.runCascades();
         }
         else {
            System.out.println ("Unknown test '"+myTest.value+"'");
            System.exit (1);
         }
      }
      catch (IOException e) {
         e.printStackTrace();
         System.exit (1);
      }
   }
}
