/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package nativeflow

class Counter(start: int) {
    var current: int = start

    fn bump(): int {
        current = current + 1
        return current
    }
}

fn sum(limit: int): int {
    var total = 0
    var i = 1
    while i <= limit {
        total = total + i
        i = i + 1
    }
    return total
}

fn parity(value: int): String {
    if value % 2 == 0 {
        return "even"
    } else {
        return "odd"
    }
}

object NativeApp {
    fn main(args: String[]): void {
        let total = sum(5)
        let counter = Counter(10)
        println("sum=${total}")
        println("parity=${parity(total)}")
        println("counter=${counter.bump()}")
        for n in range(1, 4) {
            println("n=${n}")
        }
    }
}
