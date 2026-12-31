package fixture.layers.beyond;

import permissionguard.ApplicationAllows;

/** Two classes that both speak for the application. */
public class Two {

    @ApplicationAllows({})
    static class First {
    }

    @ApplicationAllows({})
    static class Second {
    }
}
