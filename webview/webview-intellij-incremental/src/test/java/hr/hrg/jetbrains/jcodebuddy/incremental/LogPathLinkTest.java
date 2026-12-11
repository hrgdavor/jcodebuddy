package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * The build tool window turns a path in a log line into a navigation target. These tests pin what counts as one: an
 * absolute source path, with the line number the compiler reported, never a bare file name.
 */
public class LogPathLinkTest {

    @Test
    public void anAbsolutePathWithALineIsFound() {
        String line = "D:\\wrk\\_DEV\\nexios-server\\src\\Foo.java:24:0  The method x() is undefined";
        JcodeBuddyLogToolWindowFactory.PathHit hit = JcodeBuddyLogToolWindowFactory.pathInLine(line, 10);
        assertNotNull("a path inside the line must be a link", hit);
        assertEquals("D:\\wrk\\_DEV\\nexios-server\\src\\Foo.java", hit.path());
        assertEquals(24, hit.line());
    }

    @Test
    public void aPathWithoutALineOpensAtTheTop() {
        JcodeBuddyLogToolWindowFactory.PathHit hit =
                JcodeBuddyLogToolWindowFactory.pathInLine("/home/u/project/Foo.java", 4);
        assertNotNull(hit);
        assertEquals("/home/u/project/Foo.java", hit.path());
        assertEquals(1, hit.line());
    }

    @Test
    public void aRelativeFileNameIsNotALink() {
        assertNull(JcodeBuddyLogToolWindowFactory.pathInLine("FAILED [module] Foo.java:24", 5));
    }

    @Test
    public void aColumnOutsideThePathIsNotALink() {
        String line = "D:\\wrk\\Foo.java:24  error";
        assertNull(JcodeBuddyLogToolWindowFactory.pathInLine(line, line.length() - 1));
    }
}
