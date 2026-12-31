package fixture.runtime;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import permissionguard.AllowWrites;
import permissionguard.ReadOnly;
import permissionguard.PermissionViolationException;

import java.io.IOException;

/** Runs an action for every request and answers 403 if the guard blocked it. */
public class Handler implements HttpHandler {

    private final Sources.Action action;
    private final boolean writesAllowed;

    public Handler(Sources.Action action, boolean writesAllowed) {
        this.action = action;
        this.writesAllowed = writesAllowed;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        int status = 200;
        try {
            if (writesAllowed) {
                audit();
            } else {
                action.run();
            }
        } catch (PermissionViolationException e) {
            status = 403;
        } catch (Exception e) {
            status = 500;
        }
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    @ReadOnly
    public void auditInsideReadOnly() throws Exception {
        audit();
    }

    @AllowWrites
    private void audit() throws Exception {
        action.run();
    }
}
