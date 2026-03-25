/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package concurrent

object ConcurrentApp {
    fn main(args: String[]): void {
        let pool = fixedPool(4)
        let left = async(pool, () -> 21)
        let right = async(pool, () -> 21)
        let leftValue: Integer = await(left)
        let rightValue: Integer = await(right)
        println("sum=${leftValue + rightValue}")

        let counts: ConcurrentMap<String, AtomicInt> = concurrentMap()
        let hitsCounter: AtomicInt = counts.computeIfAbsent("hits", k -> atomicInt(0))
        hitsCounter.incrementAndGet()
        hitsCounter.incrementAndGet()
        println("hits=${hitsCounter.get()}")

        pool.shutdown()
    }
}
