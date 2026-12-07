package com.loadpilot.backend.service.execution;

import java.io.IOException;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.CookieStore;
import java.net.HttpCookie;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cookies d'un utilisateur virtuel, geres comme un navigateur (domaine, chemin, expiration, Secure). Mode Session : les
 * cookies poses par la connexion sont gardes d'une iteration a l'autre, avec leur derniere valeur.
 */
final class VirtualUserCookieJar extends CookieHandler {

    private final CookieManager manager = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);
    /** Noms des cookies de la session de connexion, gardes par clear(). */
    private volatile Set<String> sessionCookies = Set.of();

    @Override
    public Map<String, List<String>> get(URI uri, Map<String, List<String>> requestHeaders) throws IOException {
        Map<String, List<String>> automatic = manager.get(uri, requestHeaders);
        Set<String> explicit = explicitCookieNames(requestHeaders);
        if (explicit.isEmpty()) return automatic;
        Map<String, List<String>> filtered = new LinkedHashMap<>();
        automatic.forEach((header, values) -> {
            List<String> kept = new ArrayList<>();
            for (String pair : values) {
                if (!explicit.contains(cookieName(pair))) kept.add(pair);
            }
            filtered.put(header, kept);
        });
        return filtered;
    }

    @Override
    public void put(URI uri, Map<String, List<String>> responseHeaders) throws IOException {
        manager.put(uri, responseHeaders);
    }

    /** Debut d'iteration : oublie les cookies, sauf ceux de la session de connexion. */
    void clear() {
        CookieStore store = manager.getCookieStore();
        Set<String> kept = sessionCookies;
        if (kept.isEmpty()) {
            store.removeAll();
            return;
        }
        // Copie : getCookies() est une vue de la liste que remove() modifie.
        for (HttpCookie cookie : new ArrayList<>(store.getCookies())) {
            if (!kept.contains(cookie.getName())) store.remove(null, cookie);
        }
    }

    /** Fin de la connexion : les cookies presents sont ceux de la session, gardes d'une iteration a l'autre. */
    void keepAsSession() {
        Set<String> names = new HashSet<>();
        for (HttpCookie cookie : manager.getCookieStore().getCookies()) names.add(cookie.getName());
        sessionCookies = Set.copyOf(names);
    }

    /** Oublie tous les cookies, session comprise (avant une nouvelle connexion). */
    void forgetSession() {
        sessionCookies = Set.of();
        manager.getCookieStore().removeAll();
    }

    /** Un cookie "name" non expire est garde. */
    boolean contains(String name) {
        for (HttpCookie cookie : manager.getCookieStore().getCookies()) {
            if (cookie.getName().equals(name)) return true;
        }
        return false;
    }

    /** Nombre de cookies gardes (tests). */
    int size() {
        return manager.getCookieStore().getCookies().size();
    }

    /** Noms des cookies deja ecrits dans l'en-tete Cookie de l'etape ("a=1; b=2" -> a, b). */
    private static Set<String> explicitCookieNames(Map<String, List<String>> requestHeaders) {
        Set<String> names = new HashSet<>();
        if (requestHeaders == null) return names;
        requestHeaders.forEach((header, values) -> {
            if (!"cookie".equalsIgnoreCase(header) || values == null) return;
            for (String value : values) {
                for (String pair : value.split(";")) {
                    String name = cookieName(pair);
                    if (!name.isEmpty()) names.add(name);
                }
            }
        });
        return names;
    }

    private static String cookieName(String pair) {
        int equals = pair.indexOf('=');
        return (equals < 0 ? pair : pair.substring(0, equals)).trim();
    }
}
