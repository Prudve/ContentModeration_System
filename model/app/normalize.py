import unicodedata
import re

# Translation maps
CYRILLIC_MAP = str.maketrans("аеорс", "aeopc")
LEET_MAP = str.maketrans("013457@$", "oieastas")

def _collapse_spaced_letters(text: str) -> str:
    """
    Collapses spaced or dotted letters (e.g., 'k.i.l.l' -> 'kill', 'f r e e' -> 'free').
    Limits the separator to EXACTLY ONE space or dot. This preserves double-spaces 
    between actual words so that 'f r e e  g i f t' becomes 'free  gift' and 
    correctly triggers Tier 1 phrase regexes.
    """
    def replacer(match):
        return re.sub(r'[ .]', '', match.group(0))
    
    # Matches sequences of single alphanumeric characters separated by exactly one space or dot
    return re.sub(r'\b(?:[a-z0-9][ .])+[a-z0-9]\b', replacer, text)

def normalize_text(text: str) -> str:
    if not text:
        return ""

    # 1. NFKC normalize and lowercase
    text = unicodedata.normalize('NFKC', text).lower()

    # 2. Strip zero-width characters (ZWSP, ZWNJ, ZWJ, BOM)[cite: 1]
    text = re.sub(r'[\u200B-\u200F\uFEFF]', '', text)

    # 3. Homoglyph map (Cyrillic to Latin)[cite: 1]
    text = text.translate(CYRILLIC_MAP)

    # 4. Collapse spaced/dotted letters[cite: 1]
    # CRITICAL FIX: This MUST run before the leetspeak map. 
    # If text is "p h r 3 3", it must collapse to "phr33" first so the leet map 
    # recognizes it as a mixed alphanumeric token.
    text = _collapse_spaced_letters(text)

    # 5. Leetspeak map (applied only to mixed alphanumeric tokens)[cite: 1]
    def leet_replace(match):
        word = match.group(0)
        # Only translate if the token contains at least one letter AND one leet character
        if re.search(r'[a-z]', word) and re.search(r'[013457@$]', word):
            return word.translate(LEET_MAP)
        return word
    
    text = re.sub(r'\S+', leet_replace, text)

    # 6. Collapse 3+ repeated characters to 2[cite: 1]
    text = re.sub(r'(.)\1{2,}', r'\1\1', text)

    return text.strip()