/**
 * Copyright (c) 2026, by the Authors: John E Lloyd (UBC)
 *
 * This software is freely available under a 2-clause BSD license. Please see
 * the LICENSE file in the ArtiSynth distribution directory for details.
 */
package maspack.util;

import java.util.*;

/**
 * Tests LongHashMap and LongHashSet against HashMap and HashSet using random
 * sequences of operations.
 */
public class LongHashMapTest extends UnitTest {

   void chk (String msg, Object res, Object chk) {
      if (!Objects.equals (res, chk)) {
         throw new TestException (msg+": got "+res+", expected "+chk);
      }
   }

   void testRandom (int numOps, int keyRange) {
      Random rand = RandomGenerator.get();
      LongHashMap<Integer> map = new LongHashMap<>();
      HashMap<Long,Integer> chkMap = new HashMap<>();
      LongHashSet set = new LongHashSet();
      HashSet<Long> chkSet = new HashSet<>();
      for (int i=0; i<numOps; i++) {
         // keys from a small range, plus edge-like keys and extreme values
         long key;
         switch (rand.nextInt (4)) {
            case 0: key = rand.nextInt (keyRange); break;
            case 1: key = (((long)rand.nextInt(keyRange)) << 32) |
                     rand.nextInt(keyRange); break;
            case 2: key = -rand.nextInt (keyRange); break;
            default: key = rand.nextBoolean() ?
                  Long.MAX_VALUE-rand.nextInt(3) : Long.MIN_VALUE+rand.nextInt(3);
         }
         int op = rand.nextInt (10);
         if (op < 5) {
            int val = rand.nextInt (1000);
            chk ("put", map.put (key, val), chkMap.put (key, val));
            chk ("add", set.add (key), chkSet.add (key));
         }
         else if (op < 8) {
            chk ("remove", map.remove (key), chkMap.remove (key));
            chk ("set remove", set.remove (key), chkSet.remove (key));
         }
         else {
            chk ("get", map.get (key), chkMap.get (key));
            chk (
               "containsKey", map.containsKey (key), chkMap.containsKey (key));
            chk ("contains", set.contains (key), chkSet.contains (key));
         }
         chk ("size", map.size(), chkMap.size());
         chk ("set size", set.size(), chkSet.size());
         if (rand.nextInt (numOps/4) == 0) {
            map.clear();
            chkMap.clear();
            set.clear();
            chkSet.clear();
         }
      }
      // final contents
      long[] keys = map.keys();
      chk ("num keys", keys.length, chkMap.size());
      for (long k : keys) {
         chk ("key value", map.get(k), chkMap.get(k));
      }
      long[] vals = set.toArray();
      chk ("num values", vals.length, chkSet.size());
      for (long v : vals) {
         chk ("value present", chkSet.contains(v), true);
      }
   }

   public void test() {
      testRandom (100000, 20);
      testRandom (100000, 1000);
      testRandom (100000, 100000);
   }

   public static void main (String[] args) {
      RandomGenerator.setSeed (0x1234);
      new LongHashMapTest().runtest();
   }
}
