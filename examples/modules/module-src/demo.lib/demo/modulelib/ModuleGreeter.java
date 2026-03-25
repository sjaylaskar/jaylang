/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package demo.modulelib;

public final class ModuleGreeter {
    private ModuleGreeter() {
    }

    public static String greet(String name) {
        return "Hello from module " + name + "!";
    }
}
