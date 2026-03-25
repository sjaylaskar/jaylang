/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package database

import jaylang.lang.Jay
import jaylang.lang.JayDb

object DatabaseApp {
    fn main(args: String[]): void {
        let name = Jay.arg(args, 0, "demo")
        let connection = JayDb.connect("jdbc:jaymem:${name}")
        JayDb.exec(connection, "create table people (id int, name varchar)")
        JayDb.exec(connection, "insert into people values (1, 'Ada')")
        JayDb.exec(connection, "insert into people values (2, 'Grace')")
        let names = JayDb.queryStrings(connection, "select name from people order by id")
        println(names.get(0))
        println(names.get(1))
        connection.close()
    }
}
