/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package nativeadvanced

import java.util.List
import java.util.Map
import java.util.Set
import java.util.stream.Collectors
import java.util.stream.Stream

object AdvancedCollectionsApp {
    fn main(args: String[]): void {
        let grouped = List.of("ada", "alan", "grace", "guido").stream().collect(
            Collectors.groupingBy(
                s -> s.length(),
                Collectors.mapping(s -> s.toUpperCase(), Collectors.toList())
            )
        )
        let names = grouped.get(3)
        println(names.get(0))

        let partitioned = List.of("a", "bb", "ccc").stream().collect(
            Collectors.partitioningBy(
                s -> s.length() > 1,
                Collectors.collectingAndThen(Collectors.toList(), values -> values.size())
            )
        )
        println(partitioned.get(true))

        let counts = List.of("a", "bb", "ccc").stream().collect(Collectors.toMap(s -> s, s -> s.length()))
        println(counts.get("bb"))

        let names2 = List.of("a", "bb", "ccc", "dddd", "eeeee", "ffffff", "ggggggg", "hhhhhhhh", "iiiiiiiii", "jjjjjjjjjj", "kkkkkkkkkkk")
        println(names2.get(10))

        let quick = Map.of("x", 1, "yy", 2)
        println(quick.get("yy"))

        let big = Map.ofEntries(
            Map.entry("a", 1), Map.entry("bb", 2), Map.entry("ccc", 3), Map.entry("dddd", 4), Map.entry("eeeee", 5),
            Map.entry("ffffff", 6), Map.entry("ggggggg", 7), Map.entry("hhhhhhhh", 8), Map.entry("iiiiiiiii", 9), Map.entry("jjjjjjjjjj", 10), Map.entry("kkkkkkkkkkk", 11)
        )
        println(big.get("kkkkkkkkkkk"))

        let flags = Set.of("left", "right", "center")
        println(flags.contains("right"))

        let total = Stream.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11).reduce(0, (acc, n) -> acc + n)
        println(total)
    }
}
