package uk.gov.moj.cpp.courtscheduler.domain;

/**
 * SPRDT-1670: the room-dependent fields of a Crown session created on the fly, resolved from CP
 * reference data by the service layer and handed to the repository, which cannot reach reference
 * data itself (the persistence module does not depend on the common module).
 *
 * <p>{@code courtRoomId} is the reference-data courtroom the session is created in: the requested
 * room, or the centre's lowest-numbered courtroom for a DRAFT session that requested none. A
 * {@code null} {@code courtRoomId} means reference data gave no courtroom (see {@link #unresolved()}).</p>
 */
public record CrownFallbackSessionDetails(String courtRoomId,
                                          String courtRoomName,
                                          Integer courtRoomNumber,
                                          String ouCode,
                                          String courtHouseName,
                                          String operationalUnit) {

    /** No reference-data courtroom: the repository keeps its sibling-session / request fallbacks. */
    public static CrownFallbackSessionDetails unresolved() {
        return new CrownFallbackSessionDetails(null, null, null, null, null, null);
    }

    public boolean resolved() {
        return courtRoomId != null;
    }
}
