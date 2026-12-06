package ac.core.service.meta;

import ac.core.persistence.MetaRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Global search across the meta dictionaries: the sets and their members.
 *
 * <p>The query is a list of words separated by blanks, all of which have to match (AND). A word may
 * carry a scope, {@code name:} for set names, {@code member:} for member names and {@code remark:} for
 * member remarks; a word without a scope matches any of them. A quoted word keeps its blanks, and
 * {@code !} or {@code not:} in front of a word negates it, the same way the other search boxes of the
 * application work.
 */
@Service
public class MetaSearchService {

    /** Maximum number of set hits a single query answers. */
    static final int HIT_LIMIT = 100;

    /** Maximum number of member hits a single query answers. */
    static final int MEMBER_HIT_LIMIT = 300;

    private static final int SNIPPET_BEFORE = 24;
    private static final int SNIPPET_AFTER = 48;

    /** Scope a word is limited to; {@code ANY} matches every searchable attribute. */
    private enum Scope {
        ANY, NAME, MEMBER, REMARK
    }

    private final MetaRepository meta;

    public MetaSearchService(MetaRepository meta) {
        this.meta = meta;
    }

    /**
     * One matching set.
     *
     * @param setId     set id
     * @param name      name shown by the page, without the group prefix
     * @param storedName name stored on the set
     * @param kind      member kind, for example {@code VALUE} or {@code VALIDATION}
     * @param groupName group the set belongs to, {@code null} when it is not grouped
     * @param system    true for a system set
     * @param builtIn   true for a built-in set
     * @param matchedIn attribute that matched: {@code name}, {@code member} or {@code remark}
     * @param snippet   text around the match, already collapsed, empty when the set name matched
     */
    public record SetHit(String setId, String name, String storedName, String kind, String groupName,
            boolean system, boolean builtIn, String matchedIn, String snippet) {
    }

    /**
     * One matching member.
     *
     * @param setId     owning set id
     * @param setName   name of that set, without the group prefix
     * @param itemId    member id
     * @param label     member name
     * @param setKind   kind of the owning set
     * @param matchedIn attribute that matched: {@code member} or {@code remark}
     * @param snippet   text around the match, already collapsed
     */
    public record MemberHit(String setId, String setName, String itemId, String label, String setKind,
            String matchedIn, String snippet) {
    }

    /**
     * Result of one search.
     *
     * @param query   normalized query
     * @param total   number of hits, sets and members together
     * @param sets    matching sets
     * @param members matching members
     */
    public record Result(String query, int total, List<SetHit> sets, List<MemberHit> members) {

        public Result {
            sets = List.copyOf(sets);
            members = List.copyOf(members);
        }
    }

    /**
     * Searches the dictionaries of one tenant.
     *
     * @param query search expression, may be blank
     * @return the hits, empty for a blank query
     */
    public Result search(String tenantId, String query) {
        List<Term> terms = parse(query);
        if (terms.isEmpty()) {
            return new Result("", 0, List.of(), List.of());
        }
        List<MetaRepository.MetaSetRow> sets = meta.sets(tenantId);
        Map<String, String> prefixes = prefixes(tenantId);
        Map<String, String> groupNames = groupNames(tenantId);
        Map<String, List<MetaRepository.MetaItemRow>> items = new LinkedHashMap<>();
        meta.allItems(tenantId).forEach(item -> items
                .computeIfAbsent(item.setId(), key -> new ArrayList<>()).add(item));

        List<SetHit> setHits = new ArrayList<>();
        List<MemberHit> memberHits = new ArrayList<>();
        for (MetaRepository.MetaSetRow set : sets) {
            String prefix = set.groupId() == null ? null : prefixes.get(set.groupId());
            String display = MetaSetNames.displayName(set.name(), prefix);
            List<MetaRepository.MetaItemRow> members = items.getOrDefault(set.id(), List.of());
            boolean system = MetaSetType.SYSTEM.name().equals(set.setType());
            String matchedIn = matchSet(display, set.name(), members, terms);
            if (matchedIn != null) {
                setHits.add(new SetHit(set.id(), display, set.name(), MetaSetType.displayKind(set.id(),
                        set.setType()), set.groupId() == null ? null : groupNames.get(set.groupId()),
                        system, !system && RequiredMeta.isFixedSet(set.id()), matchedIn,
                        "name".equals(matchedIn) ? "" : snippetOf(members, terms)));
            }
            for (MetaRepository.MetaItemRow member : members) {
                String memberMatch = matchMember(member, terms);
                if (memberMatch != null) {
                    memberHits.add(new MemberHit(set.id(), display, member.id(), member.label(),
                            MetaSetType.displayKind(set.id(), set.setType()), memberMatch,
                            snippet("remark".equals(memberMatch) ? member.remark() : member.label(), terms)));
                }
            }
        }
        if (setHits.size() > HIT_LIMIT) {
            setHits = setHits.subList(0, HIT_LIMIT);
        }
        if (memberHits.size() > MEMBER_HIT_LIMIT) {
            memberHits = memberHits.subList(0, MEMBER_HIT_LIMIT);
        }
        return new Result(normalized(query), setHits.size() + memberHits.size(), setHits, memberHits);
    }

    /** Group id to the prefix of its sets. */
    private Map<String, String> prefixes(String tenantId) {
        Map<String, String> prefixes = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow group : meta.items(tenantId, RequiredMeta.META_SET_GROUP_SET_ID)) {
            prefixes.put(group.id(), MetaSetNames.normalizePrefix(group.content()));
        }
        return prefixes;
    }

    /** Group id to its name. */
    private Map<String, String> groupNames(String tenantId) {
        Map<String, String> names = new LinkedHashMap<>();
        for (MetaRepository.MetaItemRow group : meta.items(tenantId, RequiredMeta.META_SET_GROUP_SET_ID)) {
            names.put(group.id(), group.label());
        }
        return names;
    }

    /**
     * Matches one set: its name, or any of its members.
     *
     * @return the attribute the first positive word hit ({@code name}, {@code member} or
     *         {@code remark}), {@code null} when the set is not a hit
     */
    private static String matchSet(String displayName, String storedName,
            List<MetaRepository.MetaItemRow> members, List<Term> terms) {
        String matchedIn = null;
        for (Term term : terms) {
            boolean inName = contains(displayName, term.text()) || contains(storedName, term.text());
            boolean inMember = members.stream().anyMatch(member -> contains(member.label(), term.text()));
            boolean inRemark = members.stream().anyMatch(member -> contains(member.remark(), term.text()));
            boolean found = switch (term.scope()) {
                case NAME -> inName;
                case MEMBER -> inMember;
                case REMARK -> inRemark;
                case ANY -> inName || inMember || inRemark;
            };
            // a negated word has to be absent, a positive one present
            if (found == term.negate()) {
                return null;
            }
            if (found && matchedIn == null) {
                matchedIn = inName ? "name" : inMember ? "member" : "remark";
            }
        }
        // a query built only of negations reports the set name as the reason it was found
        return matchedIn == null ? "name" : matchedIn;
    }

    /**
     * Matches one member: its name or its remark.
     *
     * @return the attribute that matched ({@code member} or {@code remark}), {@code null} when the
     *         member is not a hit
     */
    private static String matchMember(MetaRepository.MetaItemRow member, List<Term> terms) {
        String matchedIn = null;
        for (Term term : terms) {
            boolean inLabel = term.scope() != Scope.REMARK && contains(member.label(), term.text());
            boolean inRemark = term.scope() != Scope.MEMBER && contains(member.remark(), term.text());
            boolean found = term.scope() == Scope.NAME ? false : inLabel || inRemark;
            if (found == term.negate()) {
                return null;
            }
            if (found && matchedIn == null) {
                matchedIn = inLabel ? "member" : "remark";
            }
        }
        return matchedIn == null ? "member" : matchedIn;
    }

    /** Snippet of the first member attribute one of the positive words matched. */
    private static String snippetOf(List<MetaRepository.MetaItemRow> members, List<Term> terms) {
        for (Term term : terms) {
            if (term.negate()) {
                continue;
            }
            for (MetaRepository.MetaItemRow member : members) {
                if (contains(member.label(), term.text())) {
                    return snippet(member.label(), terms);
                }
                if (contains(member.remark(), term.text())) {
                    return snippet(member.remark(), terms);
                }
            }
        }
        return "";
    }

    /** One search word with its optional scope and negation. */
    private record Term(Scope scope, String text, boolean negate) {
    }

    /**
     * Splits a query into words, honouring quotes and the {@code !} / {@code not:} prefixes.
     *
     * @param query raw query text
     * @return the words in typing order, empty when the query holds nothing searchable
     */
    private static List<Term> parse(String query) {
        List<Term> terms = new ArrayList<>();
        if (query == null) {
            return terms;
        }
        String text = query.trim();
        int index = 0;
        while (index < text.length()) {
            if (Character.isWhitespace(text.charAt(index))) {
                index++;
                continue;
            }
            boolean negate = false;
            if (text.charAt(index) == '!') {
                negate = true;
                index++;
            }
            // "not:" may sit in front of a qualifier as well, so it is read before the scope
            if (text.regionMatches(true, index, "not:", 0, 4)) {
                negate = true;
                index += 4;
            }
            int start = index;
            Scope scope = Scope.ANY;
            int colon = text.indexOf(':', start);
            if (colon > start && isScopeWord(text.substring(start, colon))) {
                scope = scopeOf(text.substring(start, colon));
                index = colon + 1;
            }
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
                index++;
            }
            StringBuilder word = new StringBuilder();
            if (index < text.length() && text.charAt(index) == '"') {
                index++;
                while (index < text.length() && text.charAt(index) != '"') {
                    word.append(text.charAt(index));
                    index++;
                }
                index++;
            } else {
                int wordStart = index;
                while (index < text.length() && !Character.isWhitespace(text.charAt(index))) {
                    index++;
                }
                word.append(text, wordStart, index);
            }
            String value = word.toString().trim();
            if (!value.isEmpty()) {
                terms.add(new Term(scope, value.toLowerCase(Locale.ROOT), negate));
            }
        }
        return terms;
    }

    private static boolean isScopeWord(String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        return "name".equals(lower) || "member".equals(lower) || "remark".equals(lower);
    }

    private static Scope scopeOf(String token) {
        return switch (token.toLowerCase(Locale.ROOT)) {
            case "name" -> Scope.NAME;
            case "member" -> Scope.MEMBER;
            case "remark" -> Scope.REMARK;
            default -> Scope.ANY;
        };
    }

    private static String normalized(String query) {
        return query == null ? "" : query.trim();
    }

    private static boolean contains(String haystack, String needle) {
        return haystack != null && haystack.toLowerCase(Locale.ROOT).contains(needle);
    }

    /** Text around the first match, collapsed to one line. */
    static String snippet(String text, List<Term> terms) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        String lower = flat.toLowerCase(Locale.ROOT);
        int index = -1;
        String needle = "";
        for (Term term : terms) {
            index = lower.indexOf(term.text());
            if (index >= 0) {
                needle = term.text();
                break;
            }
        }
        if (index < 0) {
            return flat.length() > SNIPPET_BEFORE + SNIPPET_AFTER
                    ? flat.substring(0, SNIPPET_BEFORE + SNIPPET_AFTER) + "…" : flat;
        }
        int start = Math.max(0, index - SNIPPET_BEFORE);
        int end = Math.min(flat.length(), index + needle.length() + SNIPPET_AFTER);
        return (start > 0 ? "…" : "") + flat.substring(start, end) + (end < flat.length() ? "…" : "");
    }
}
