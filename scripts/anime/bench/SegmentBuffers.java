// JVM allocation microbenchmark. Run with java SegmentBuffers.java
import java.io.*;
import java.lang.management.ManagementFactory;
import java.security.*;
import java.util.Random;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

class SegmentBuffers {
    static Cipher cipher(int mode) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(mode, new SecretKeySpec(new byte[16], "AES"), new IvParameterSpec(new byte[16]));
        return c;
    }
    public static void main(String[] args) throws Exception {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        var plain = new byte[4 * 1024 * 1024];
        new Random(42).nextBytes(plain);
        var encoded = cipher(Cipher.ENCRYPT_MODE).doFinal(plain);
        var expected = MessageDigest.getInstance("SHA-256").digest(plain);
        System.out.println("pair,streaming,allocated_bytes,elapsed_us");
        for (int i = -4; i <= 7; i++) {
            for (int j = 0; j < 2; j++) {
                boolean stream = ((i+j)&1) == 1;
                var input = new ByteArrayInputStream(encoded);
                var hash = MessageDigest.getInstance("SHA-256");
                var output = new DigestOutputStream(OutputStream.nullOutputStream(), hash);
                var c = cipher(Cipher.DECRYPT_MODE);
                long before = bean.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                if (stream) {
                    byte[] buf = new byte[65536], out = new byte[65536+32];
                    for (int n; (n = input.read(buf)) != -1;)
                        output.write(out, 0, c.update(buf, 0, n, out));
                    output.write(out, 0, c.doFinal(out, 0));
                } else {
                    output.write(c.doFinal(input.readAllBytes()));
                }
                long elapsed = (System.nanoTime()-start)/1000;
                long allocated = bean.getCurrentThreadAllocatedBytes()-before;
                if (!MessageDigest.isEqual(expected, hash.digest())) throw new AssertionError();
                if (i > 0) System.out.printf("%d,%b,%d,%d%n", i, stream, allocated, elapsed);
            }
        }
    }
}
