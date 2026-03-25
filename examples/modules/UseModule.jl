/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package demo.modules

import demo.modulelib.ModuleGreeter

class UseModule {
    static fn main(args: String[]): void {
        println(ModuleGreeter.greet("JayLang"))
    }
}
