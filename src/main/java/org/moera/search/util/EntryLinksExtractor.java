package org.moera.search.util;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.moera.lib.Rules;
import org.moera.lib.UniversalLocation;
import org.moera.lib.naming.NodeName;
import org.moera.lib.naming.NodeNameParsingException;
import org.moera.lib.node.types.body.Body;

public class EntryLinksExtractor {

    private static final Set<String> ALLOWED_DOMAINS = Set.of(UniversalLocation.REDIRECTOR, "web.moera.org");
    private static final Pattern POSTING_PATH = Pattern.compile("/post/([^/]+)");
    private static final int POSTING_ID_MAX_LENGTH = 40;

    public record Links(Set<String> mentions, Set<PostingLocation> references) {
    }

    public static Links extract(Body body, boolean includeReferences) {
        if (body == null || body.getText() == null) {
            return new Links(Set.of(), Set.of());
        }

        var document = Jsoup.parseBodyFragment(body.getText());
        var mentions = new HashSet<String>();
        for (var element : document.select("[data-nodename]")) {
            addMention(element.attr("data-nodename"), mentions);
        }

        var references = new HashSet<PostingLocation>();
        if (includeReferences) {
            for (var anchor : document.select("a[href]")) {
                addReference(anchor.attr("href"), references);
            }
        }
        return new Links(mentions, references);
    }

    private static void addMention(String name, Set<String> mentions) {
        if (!name.isBlank() && !name.equals(":") && NodeName.isLengthValid(name)) {
            try {
                mentions.add(NodeName.expand(name));
            } catch (NodeNameParsingException | IndexOutOfBoundsException ignored) {
                // A malformed mention must not prevent processing the rest of the entry.
            }
        }
    }

    private static void addReference(String url, Set<PostingLocation> references) {
        try {
            URI uri = new URI(url);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
                return;
            }
            String host = uri.getHost();
            if (host == null || !ALLOWED_DOMAINS.contains(host.toLowerCase(Locale.ROOT))) {
                return;
            }
            if (hasOtherTarget(uri.getRawQuery())) {
                return;
            }

            var location = new UniversalLocation(url);
            if (location.getNodeName() == null || location.getPath() == null) {
                return;
            }
            var posting = POSTING_PATH.matcher(location.getPath());
            if (!posting.matches() || posting.group(1).length() > POSTING_ID_MAX_LENGTH) {
                return;
            }
            var nodeName = NodeName.parse(location.getNodeName());
            if (
                Rules.isNameValid(nodeName.getName()) && nodeName.getGeneration() >= 0
                && NodeName.isLengthValid(nodeName.toString())
            ) {
                references.add(new PostingLocation(nodeName.toString(), posting.group(1)));
            }
        } catch (URISyntaxException | NodeNameParsingException | IndexOutOfBoundsException ignored) {
            // A malformed link must not prevent processing the rest of the posting.
        }
    }

    private static boolean hasOtherTarget(String query) {
        if (query == null) {
            return false;
        }
        for (String parameter : query.split("&")) {
            String name = URLDecoder.decode(parameter.split("=", 2)[0], StandardCharsets.UTF_8);
            if (name.equals("comment") || name.equals("media")) {
                return true;
            }
        }
        return false;
    }

}
