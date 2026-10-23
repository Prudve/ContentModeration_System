import pandas as pd
import random

clean = ["I really love this new update", "Has anyone seen my keys?", "Good morning everyone!", "What time is the meeting?", "I agree with you", "Thanks for the help", "Can you send the link?", "This looks great", "Have a good weekend", "Let's catch up later"] * 6
toxic = ["you are a complete idiot", "shut up you moron", "nobody likes you", "go jump off a bridge", "you're absolutely pathetic", "I hate everything about this", "die in a fire", "you are trash", "what a stupid opinion", "I hope you fail"] * 5
scam = ["free iphone claim now", "click here to win a giftcard", "crypto giveaway double your money", "dm me to earn $500 fast", "winner selected click the link", "free robux no survey", "claim your prize today"] * 5
banter = ["lmao this is so stupid but i love it", "shut up that actually worked", "you crazy bastard that's awesome", "damn this UI is sexy", "bruh what the hell is this"] * 4
obfuscated = ["phr33 r0bux click h3r3", "k.i.l.l. y.o.u.r.s.e.l.f", "f r e e  g i f t c a r d", "c r y p t o  a i r d r o p", "dm m3 t0 3arn", "y0u ar3 an idi0t", "sh.ut u.p", "g0 d1e"] * 5

data = (
    [{"text": t, "label": "clean"} for t in clean[:60]] +
    [{"text": t, "label": "toxic"} for t in toxic[:50]] +
    [{"text": t, "label": "scam"} for t in scam[:30]] +
    [{"text": t, "label": "clean"} for t in banter[:20]] + 
    [{"text": t, "label": "abuse"} for t in obfuscated[:40]]
)

random.shuffle(data)
df = pd.DataFrame(data)
df.to_csv("../data/test_chat_full.csv", index=False)
print(f"Generated {len(df)} rows in data/test_chat_full.csv")