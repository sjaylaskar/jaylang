/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package demo.classpath

import demo.classlib.LibraryUtil

class UseLibrary {
    static fn main(args: String[]): void {
        println(LibraryUtil.message("JayLang"))
    }
}
