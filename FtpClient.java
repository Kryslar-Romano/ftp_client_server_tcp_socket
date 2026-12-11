import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

/**
 * FTP Client.
 * Usage: java FtpClient [serverIP] [port]     (defaults: 127.0.0.1 2121)
 *
 * Commands once logged in:
 *   ls            list files on the server (also: delete, rename, size, help)
 *   get <file>    download a file into the "downloads" folder
 *   put <file>    upload a local file to the server
 *   quit          disconnect
 */
public class FtpClient {

    private static BufferedReader in;
    private static PrintWriter out;

    public static void main(String[] args) throws IOException {
        String host = (args.length > 0) ? args[0] : "127.0.0.1";
        int port = (args.length > 1) ? Integer.parseInt(args[1]) : 2121;

        Scanner sc = new Scanner(System.in);

        try (Socket control = new Socket(host, port)) {               // socket() + connect()
            in = new BufferedReader(new InputStreamReader(control.getInputStream(), StandardCharsets.UTF_8));
            out = new PrintWriter(new OutputStreamWriter(control.getOutputStream(), StandardCharsets.UTF_8), true);

            System.out.println("Client online");
            readReply();                                              // 220 Welcome

            // ---- login ----
            System.out.print("Username: ");
            send("USER " + sc.nextLine().trim());
            readReply();
            System.out.print("Password: ");
            send("PASS " + sc.nextLine().trim());
            if (!readReply().startsWith("230")) {
                System.out.println("Login failed. Exiting.");
                return;
            }

            // ---- command loop ----
            System.out.println("Type help to see all commands.");
            while (true) {
                System.out.print("ftp> ");
                if (!sc.hasNextLine()) break;
                String line = sc.nextLine().trim();
                if (line.isEmpty()) continue;

                String[] parts = line.split("\\s+", 2);
                String cmd = parts[0].toLowerCase();
                String arg = (parts.length > 1) ? parts[1] : "";

                if (cmd.equals("quit")) {
                    send("QUIT");
                    readReply();
                    break;
                } else if (cmd.equals("ls")) {
                    doList();
                } else if (cmd.equals("get") && !arg.isEmpty()) {
                    doGet(arg);
                } else if (cmd.equals("put") && !arg.isEmpty()) {
                    doPut(arg);
                } else if (cmd.equals("delete") && !arg.isEmpty()) {
                    send("DELE " + arg);
                    readReply();
                } else if (cmd.equals("rename") && arg.split("\\s+").length == 2) {
                    doRename(arg.split("\\s+"));
                } else if (cmd.equals("size") && !arg.isEmpty()) {
                    send("SIZE " + arg);
                    readReply();
                } else if (cmd.equals("help")) {
                    send("HELP");
                    readReply();
                    printHelp();
                } else {
                    System.out.println("Unknown command or missing file name. Type 'help' to see all commands.");
                }
            }
        } catch (IOException e) {
            System.out.println("Could not connect or connection lost: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- LIST
    private static void doList() throws IOException {
        Socket data = openPassive();
        if (data == null) return;

        send("LIST");
        if (!readReply().startsWith("150")) { data.close(); return; }

        try (Socket d = data;
             BufferedReader dr = new BufferedReader(new InputStreamReader(d.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = dr.readLine()) != null) System.out.println("   " + line);
        }
        readReply();                                                  // 226 Transfer complete
    }

    // ---------------------------------------------------------------- RETR (download)
    private static void doGet(String name) throws IOException {
        Socket data = openPassive();
        if (data == null) return;

        send("RETR " + name);
        if (!readReply().startsWith("150")) { data.close(); return; }

        new File("downloads").mkdirs();
        File target = new File("downloads", new File(name).getName());
        try (Socket d = data;
             InputStream is = d.getInputStream();
             FileOutputStream fos = new FileOutputStream(target)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
        }
        readReply();                                                  // 226 Transfer complete
        System.out.println("Saved to " + target.getPath());
    }

    // ---------------------------------------------------------------- STOR (upload)
    private static void doPut(String name) throws IOException {
        File local = new File(name);
        if (!local.isFile()) {
            System.out.println("Local file not found: " + name);
            return;
        }
        Socket data = openPassive();
        if (data == null) return;

        send("STOR " + local.getName());
        if (!readReply().startsWith("150")) { data.close(); return; }

        try (Socket d = data;
             FileInputStream fis = new FileInputStream(local);
             OutputStream os = d.getOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) os.write(buf, 0, n);
            os.flush();
        }                                                             // closing the socket = end of file
        readReply();                                                  // 226 Transfer complete
    }

    // ---------------------------------------------------------------- RNFR + RNTO (rename)
    private static void doRename(String[] names) throws IOException {
        send("RNFR " + names[0]);
        if (readReply().startsWith("350")) {          // server found the old file
            send("RNTO " + names[1]);
            readReply();                              // 250 File renamed
        }
    }

    private static void printHelp() {
        System.out.println("Client commands:");
        System.out.println("  ls                       list files on the server");
        System.out.println("  get <file>               download a file");
        System.out.println("  put <file>               upload a file");
        System.out.println("  delete <file>            delete a file on the server");
        System.out.println("  rename <old> <new>       rename a file on the server");
        System.out.println("  size <file>              show a file's size in bytes");
        System.out.println("  help                     show this list");
        System.out.println("  quit                     disconnect");
    }

    // ---------------------------------------------------------------- helpers
    /** Sends PASV, reads "227 Entering Passive Mode (a,b,c,d,p1,p2)", connects to that port. */
    private static Socket openPassive() throws IOException {
        send("PASV");
        String reply = readReply();
        if (!reply.startsWith("227")) return null;

        String inside = reply.substring(reply.indexOf('(') + 1, reply.indexOf(')'));
        String[] p = inside.split(",");
        String ip = p[0] + "." + p[1] + "." + p[2] + "." + p[3];
        int port = Integer.parseInt(p[4].trim()) * 256 + Integer.parseInt(p[5].trim());
        return new Socket(ip, port);                                  // the DATA connection
    }

    private static void send(String command) {
        out.println(command);
    }

    private static String readReply() throws IOException {
        String line = in.readLine();
        if (line == null) throw new IOException("Server closed the connection");
        System.out.println("S: " + line);
        return line;
    }
}
