package live.tomato.auth;

/** The logged-in user, read from the JWT. */
public record AuthUser(String id, Role role) {
    /** Name of the request attribute that AuthInterceptor fills in. */
    public static final String ATTRIBUTE = "authUser";
}
