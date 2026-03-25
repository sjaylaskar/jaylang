/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package database

import jaylang.lang.Jay
import jaylang.lang.JayDb

object ExternalJdbcTemplate {
    fn main(args: String[]): void {
        if args.length < 3 {
            println("Demo mode: using built-in jdbc:jaymem:external-template")
            let connection = JayDb.connect("jdbc:jaymem:external-template")
            JayDb.exec(connection, "create table meta (message varchar)")
            JayDb.exec(connection, "insert into meta values ('JayLang external JDBC template demo')")
            let values = JayDb.queryStrings(connection, "select message from meta")
            println(values.get(0))
            connection.close()
            println("Pass <url> <user> <password> to target an external JDBC driver")
            return
        }

        let url = Jay.arg(args, 0, "jdbc:postgresql://localhost:5432/app")
        let user = Jay.arg(args, 1, "app")
        let password = Jay.arg(args, 2, "secret")
        let connection = JayDb.connect(url, user, password)
        let values = JayDb.queryStrings(connection, "select 1")
        println(values.get(0))
        connection.close()
    }
}
