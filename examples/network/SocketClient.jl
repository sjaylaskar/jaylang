/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package network

import jaylang.lang.Jay
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket

object SocketClient {
    fn main(args: String[]): void {
        if args.length == 0 {
            runDemo()
            return
        }
        let host = Jay.arg(args, 0, "127.0.0.1")
        let port = Jay.intArg(args, 1, 9099)
        let message = Jay.arg(args, 2, "ping")
        println(request(host, port, message))
    }

    fn runDemo(): void {
        let server = ServerSocket(0)
        let port = server.getLocalPort()
        spawn(() -> {
            let accepted = server.accept()
            let serverInput = BufferedReader(InputStreamReader(accepted.getInputStream()))
            let serverOutput = PrintWriter(accepted.getOutputStream(), true)
            let line = serverInput.readLine()
            serverOutput.println("echo:${line}")
            serverInput.close()
            serverOutput.close()
            accepted.close()
            server.close()
        })
        println(request("127.0.0.1", port, "ping"))
    }

    fn request(host: String, port: int, message: String): String {
        let socket = Socket(host, port)
        let output = PrintWriter(socket.getOutputStream(), true)
        let input = BufferedReader(InputStreamReader(socket.getInputStream()))
        output.println(message)
        let response = input.readLine()
        input.close()
        output.close()
        socket.close()
        return response
    }
}
