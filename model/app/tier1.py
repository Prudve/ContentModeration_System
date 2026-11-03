import re

# Shortener domains requiring moderator review
URL_SHORTENERS = {
    "bit.ly", "tinyurl.com", "goo.gl", "t.co", "is.gd", 
    "buff.ly", "ow.ly", "rebrand.ly", "tiny.cc"
}

# Explicit abuse phrases -> immediate block
HARD_ABUSE_PATTERNS = [
    r"\bkys\b",
    r"\bkill\s+your\s*self\b",
    r"\bgo\s+die\b",
    r"\bend\s+your\s*self\b",
]

# Scam phrases -> immediate block
SCAM_PATTERNS = [
    r"\bfree\s+(iphone|gift\s*card|robux|nitro|v-?bucks)\b",
    r"\bcrypto\s+(giveaway|doubl\w*|airdrop)\b",
    r"\bclaim\s+your\s+(prize|reward|gift)\b",
    r"\b(dm|message)\s+me\s+to\s+(earn|make)\b",
    r"\bmake\s+\$?\d+\s+(fast|daily|working\s+from\s+home)\b",
    r"\bclick\s+here\s+to\s+claim\b",
    r"\bwinner\s+selected\b",
    r"\b(super\s*)?sweepstakes\b",
    r"\b(big\s+)?winner\s+of\b",
    r"\bchance\s+to\s+win\b",
    r"\benter\s+you[rf]?\s+email\b",
    r"\b(win|prize\s+of)\s+[\$£€]?\d+[\d,.]*\b",
    r"\bsupermarket\s+of\s+your\s+choice\b",
    r"\b(send|share)\s+(your\s+)?(otp|password)\b",
    r"\bguaranteed\s+(profit|returns?)\b",
    r"\b(pay|transfer)\s+(verification\s+fee|money\s+to\s+claim|to\s+receive\s+your\s+prize)\b",
    r"\b(congratulations?|congrats)[!,\s]*you('ve|\s+have)?\s+won\b",
    r"\byou('ve|\s+have)?\s+won\s+(an?\s+)?(apple\s+)?(iphone|ipad|macbook|galaxy|playstation|xbox|gift\s*card|prize|reward|voucher|\$[\d,.]+)\b",
    r"\bpay\s+(\$[\d,.]+|\d+([.,]\d+)?\s*(dollars?|usd|eur|gbp))\s+(for\s+)?(shipping|delivery|handling|processing|postage)\b",
    r"\bpay\s+(for\s+)?(shipping|delivery|handling|processing|postage)\s+to\s+(get|claim|receive)\b",
    r"\b(click|tap)\s+(on\s+)?['\"]?(ok|yes|here|claim)['\"]?\s+to\s+(visit|claim|win|get|receive)\b",
    r"\bvisit\s+our\s+sponsors?\s+page\b",
    r"\bdelivered\s+within\s+\d+\s+to\s+\d+\s+days\s+by\s+(the\s+)?courier\b",
]

# Compile patterns once at startup
COMPILED_HARD_ABUSE = [re.compile(p, re.IGNORECASE) for p in HARD_ABUSE_PATTERNS]
COMPILED_SCAM = [re.compile(p, re.IGNORECASE) for p in SCAM_PATTERNS]
URL_REGEX = re.compile(r"https?://(?:www\.)?([a-zA-Z0-9.-]+)", re.IGNORECASE)


def check_tier1(text: str) -> tuple[str | None, str | None]:
    """
    Evaluates text against compiled Tier 1 rules.
    Returns: (decision, reason) where decision is 'block', 'review', or None.
    """
    # 1. URL extraction & shortener check
    for match in URL_REGEX.finditer(text):
        domain = match.group(1).lower()
        if domain in URL_SHORTENERS:
            return "review", f"url_shortener:{domain}"

    # 2. Hard abuse check -> block
    for pattern in COMPILED_HARD_ABUSE:
        hit = pattern.search(text)
        if hit:
            return "block", f"abuse_phrase:{hit.group(0)}"

    # 3. Scam pattern check -> block
    for pattern in COMPILED_SCAM:
        hit = pattern.search(text)
        if hit:
            return "block", f"scam_phrase:{hit.group(0)}"

    return None, None