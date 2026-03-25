/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package demo.classlib;

public final class LibraryUtil {
    private LibraryUtil() {
    }

    public static String message(String name) {
        return "Hello from classpath " + name + "!";
    }
}
