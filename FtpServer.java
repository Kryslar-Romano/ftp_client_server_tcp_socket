import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * FTP Server: listens on a control port and starts a new thread for every client.
 * Usage: java FtpServer [port]      (default port 2121)
 */
public class FtpServer {

    static final int DEFAULT_PORT = 2121;
    static final File ROOT = new File("ftp_root");          // folder the server shares
    static final Map<String, String> USERS = new HashMap<>(); // username -> SHA-256(password)

    public static void main(String[] args) throws IOException {
        int port = (args.length > 0) ? Integer.parseInt(args[0]) : DEFAULT_PORT;

        ROOT.mkdirs();
        USERS.put("admin", hash("1234"));
        USERS.put("student", hash("pass"));

        ExecutorService pool = Executors.newCachedThreadPool();

        try (ServerSocket serverSocket = new ServerSocket(port)){//"This creates the server socket and binds it to the port.
                                    //  It does socket(), bind() and listen() from the lab."
            System.out.println("FTP Server started on port " + port);
            System.out.println("Sharing folder: " + ROOT.getAbsolutePath());
            System.out.println("Waiting for clients...");

            while (true) {
                Socket client = serverSocket.accept();//This waits for a client. 
                // When one connects, it returns a new socket just for that client
                System.out.println("Client connected: " + client.getInetAddress().getHostAddress());
                pool.submit(new ClientHandler(client, ROOT, USERS)); // one thread per client
            }
        }
    }

    /** Converts a password to a SHA-256 hex string so plain passwords are never stored. */
    static String hash(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
