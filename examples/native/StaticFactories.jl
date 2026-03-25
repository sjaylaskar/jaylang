/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package nativestatic

import java.util.Collections
import java.util.Map
import java.util.Optional
import java.util.stream.Collectors
import java.util.stream.Stream

object StaticFactoriesApp {
    fn main(args: String[]): void {
        let single = Collections.singletonList("jay").stream().map(s -> s.length()).toList()
        println(single.get(0))

        let key = Map.entry("alpha", 1).getKey()
        println(key)

        let joined = Stream.of("a").map(s -> s + "!").collect(Collectors.joining())
        println(joined)

        let fallback = Optional.empty().orElse("done")
        println(fallback)
    }
}
