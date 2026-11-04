package com.conmod.chat.model;

/** Read-only OpenCV evidence for moderator explanations, not a fraud verdict. */
public final class ImageLayoutEvidence {
    private final Integer possibleInputFields;
    private final Boolean hasFormLayout;
    private final Integer coloredBannerCandidates;
    private final Boolean hasColoredBanner;

    public ImageLayoutEvidence(Integer possibleInputFields, Boolean hasFormLayout,
                               Integer coloredBannerCandidates, Boolean hasColoredBanner) {
        this.possibleInputFields = possibleInputFields;
        this.hasFormLayout = hasFormLayout;
        this.coloredBannerCandidates = coloredBannerCandidates;
        this.hasColoredBanner = hasColoredBanner;
    }

    public String toJson() {
        return "{\"possibleInputFields\":" + numberJson(possibleInputFields)
                + ",\"hasFormLayout\":" + booleanJson(hasFormLayout)
                + ",\"coloredBannerCandidates\":" + numberJson(coloredBannerCandidates)
                + ",\"hasColoredBanner\":" + booleanJson(hasColoredBanner) + "}";
    }

    private static String numberJson(Integer x) { return x == null ? "null" : x.toString(); }
    private static String booleanJson(Boolean x) { return x == null ? "null" : x.toString(); }
}
