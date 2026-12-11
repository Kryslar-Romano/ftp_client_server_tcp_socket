import java.io.*;
import java.net.Inet4Address;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Handles ONE client. Runs in its own thread.
 *
 * CONTROL connection : text commands from client, numbered replies from server.
 * DATA connection    : opened only for LIST / RETR / STOR (passive mode, PASV).
 */
public class ClientHandler implements Runnable {

    private final Socket control;
    private final File root;
    private final Map<String, String> users;

    private BufferedReader in;
    private PrintWriter out;

    private boolean loggedIn = false;
    private String pendingUser = null;
    private ServerSocket passiveSocket = null;
    private File renameFrom = null;                    // remembered between RNFR and RNTO

    public ClientHandler(Socket control, File root, Map<String, String> users) {
        this.control = control;
        this.root = root;
        this.users = users;
    }

    @Override
    public void run() {
        String who = control.getInetAddress().getHostAddress();
        try {
            in = new BufferedReader(new InputStreamReader(control.getInputStream(), StandardCharsets.UTF_8));
            out = new PrintWriter(new OutputStreamWriter(control.getOutputStream(), StandardCharsets.UTF_8), true);

            reply("220 Welcome to MyFTP Server");

            String line;
            while ((line = in.readLine()) != null) {
                System.out.println("[" + who + "] " + line);
                if (!handle(line)) break;
            }
        } catch (IOException e) {
            System.out.println("[" + who + "] connection error: " + e.getMessage());
        } finally {
            closePassive();
            try { control.close(); } catch (IOException ignored) { }
            System.out.println("[" + who + "] disconnected");
        }
    }

    /** Reads one command line and acts on it. Returns false when the client quits. */
    private boolean handle(String line) throws IOException {
        int space = line.indexOf(' ');
        String cmd = (space < 0 ? line : line.substring(0, space)).toUpperCase();
        String arg = (space < 0 ? "" : line.substring(space + 1)).trim();

        switch (cmd) {
            case "USER":
                pendingUser = arg;
                reply("331 Password required");
                return true;

            case "PASS":
                doPass(arg);
                return true;

            case "QUIT":
                reply("221 Goodbye");
                return false;
        }

        if (!loggedIn) {
            reply("530 Please login with USER and PASS");
            return true;
        }

        if (!cmd.equals("RNFR") && !cmd.equals("RNTO")) renameFrom = null;  // rename needs RNFR then RNTO

        switch (cmd) {
            case "PASV": doPasv();       break;
            case "LIST": doList();       break;
            case "RETR": doRetr(arg);    break;
            case "STOR": doStor(arg);    break;
            case "DELE": doDele(arg);    break;
            case "RNFR": doRnfr(arg);    break;
            case "RNTO": doRnto(arg);    break;
            case "SIZE": doSize(arg);    break;
            case "HELP": doHelp();       break;
            default:     reply("502 Command not implemented");
        }
        return true;
    }

    // ----------------------------------------------------------------- DELE (delete)
    private void doDele(String name) throws IOException {
        File file = resolve(name);
        if (file == null || !file.isFile()) {
            reply("550 File not found");
        } else if (file.delete()) {
            reply("250 File deleted");
            System.out.println("Deleted file: " + file.getName());
        } else {
            reply("550 Could not delete file");
        }
    }

    // ----------------------------------------------------------------- RNFR + RNTO (rename)
    private void doRnfr(String name) throws IOException {
        File file = resolve(name);
        if (file == null || !file.isFile()) {
            renameFrom = null;
            reply("550 File not found");
        } else {
            renameFrom = file;
            reply("350 File found, send the new name with RNTO");
        }
    }

    private void doRnto(String newName) throws IOException {
        if (renameFrom == null) {
            reply("503 Send RNFR first");
            return;
        }
        File target = resolve(newName);
        if (target == null) {
            reply("553 Invalid new name");
        } else if (target.exists()) {
            reply("553 A file with that name already exists");
        } else if (renameFrom.renameTo(target)) {
            reply("250 File renamed");
            System.out.println("Renamed " + renameFrom.getName() + " to " + target.getName());
        } else {
            reply("550 Rename failed");
        }
        renameFrom = null;
    }

    // ----------------------------------------------------------------- SIZE
    private void doSize(String name) throws IOException {
        File file = resolve(name);
        if (file == null || !file.isFile()) {
            reply("550 File not found");
        } else {
            reply("213 " + file.length());
        }
    }

    // ----------------------------------------------------------------- HELP
    private void doHelp() {
        reply("214 Commands: USER PASS PASV LIST RETR STOR DELE RNFR RNTO SIZE HELP QUIT");
    }

    // ---------------------------------------------------------------- login
    private void doPass(String password) {
        if (pendingUser == null) {
            reply("503 Send USER first");
            return;
        }
        String stored = users.get(pendingUser);
        if (stored != null && stored.equals(FtpServer.hash(password))) {
            loggedIn = true;
            reply("230 Login successful");
        } else {
            reply("530 Login incorrect");
        }
        pendingUser = null;
    }

    // ------------------------------------------------- data connection (PASV)
    private void doPasv() throws IOException {
        closePassive();
        passiveSocket = new ServerSocket(0);          // 0 = pick any free port
        passiveSocket.setSoTimeout(15000);            // wait max 15 s for the client

        int port = passiveSocket.getLocalPort();
        String ip = (control.getLocalAddress() instanceof Inet4Address)
                ? control.getLocalAddress().getHostAddress() : "127.0.0.1";

        reply("227 Entering Passive Mode (" + ip.replace('.', ',') + ","
                + (port / 256) + "," + (port % 256) + ")");
    }

    /** Waits for the client to connect to the passive port. Returns null on failure. */
    private Socket openData() {
        if (passiveSocket == null) {
            reply("425 Use PASV first");
            return null;
        }
        try {
            return passiveSocket.accept();
        } catch (IOException e) {
            reply("425 Cannot open data connection");
            return null;
        } finally {
            closePassive();                           // a passive port is used only once
        }
    }

    private void closePassive() {
        if (passiveSocket != null) {
            try { passiveSocket.close(); } catch (IOException ignored) { }
            passiveSocket = null;
        }
    }

    // ----------------------------------------------------------------- LIST
    private void doList() throws IOException {
        Socket data = openData();
        if (data == null) return;

        reply("150 Opening data connection for file list");
        try (Socket d = data;
             PrintWriter dw = new PrintWriter(new OutputStreamWriter(d.getOutputStream(), StandardCharsets.UTF_8), true)) {
            File[] files = root.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile()) dw.println(f.getName() + "\t" + f.length() + " bytes");
                }
            }
        }
        reply("226 Transfer complete");
    }

    // ----------------------------------------------------------------- RETR (download)
    private void doRetr(String name) throws IOException {
        File file = resolve(name);
        if (file == null || !file.isFile()) {
            closePassive();
            reply("550 File not found");
            return;
        }
        Socket data = openData();
        if (data == null) return;

        reply("150 Opening data connection for " + file.getName());
        try (Socket d = data;
             FileInputStream fis = new FileInputStream(file);
             OutputStream os = d.getOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) os.write(buf, 0, n);
            os.flush();
        }
        reply("226 Transfer complete");
        System.out.println("Sent file: " + file.getName());
    }

    // ----------------------------------------------------------------- STOR (upload)
    private void doStor(String name) throws IOException {
        File file = resolve(name);
        if (file == null) {
            closePassive();
            reply("553 Invalid file name");
            return;
        }
        Socket data = openData();
        if (data == null) return;

        reply("150 Ready to receive " + file.getName());
        try (Socket d = data;
             InputStream is = d.getInputStream();
             FileOutputStream fos = new FileOutputStream(file)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
        }
        reply("226 Transfer complete");
        System.out.println("Received file: " + file.getName());
    }

    // ----------------------------------------------------------------- helpers
    /**
     * Maps a file name to a file inside the shared folder.
     * Returns null for empty names or names like "../secret.txt" (path traversal).
     */
    private File resolve(String name) throws IOException {
        if (name.isEmpty()) return null;
        File f = new File(root, name).getCanonicalFile();
        if (!root.getCanonicalFile().equals(f.getParentFile())) return null;
        return f;
    }

    private void reply(String message) {
        out.println(message);
    }
}
