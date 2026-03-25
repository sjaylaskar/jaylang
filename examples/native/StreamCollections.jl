/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package nativestreams

import java.util.LinkedHashMap
import java.util.List
import java.util.Map
import java.util.Optional
import java.util.stream.Collectors

object StreamCollectionsApp {
    fn main(args: String[]): void {
        let names: List<String> = list("ada", "grace", "linus")
        let lengths = names.stream().map((name: String) -> {
            let size = name.length()
            return size + 1
        }).filter(n -> n > 4).toList()
        println("count=${lengths.size()}")
        println("sum=${lengths.get(0) + lengths.get(1)}")

        let maybe = Optional.of("jay").map(s -> s.length()).orElse(0)
        println("maybe=${maybe}")

        let counts: LinkedHashMap<String, Integer> = LinkedHashMap()
        counts.put("alpha", 1)
        counts.put("beta", 2)
        let keys = counts.entrySet().stream().map(entry -> entry.getKey()).toList()
        let doubled = counts.values().stream().map(v -> v * 2).collect(Collectors.toList())
        println(keys.get(0))
        println(doubled.get(1))
    }
}
