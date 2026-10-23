import sys
import os
import time
import pandas as pd
import numpy as np

print("Booting up PyTorch and loading models into GPU (this takes a few seconds)...")

# Ensure the app module can be imported from the eval directory
sys.path.append(os.path.abspath(os.path.join(os.path.dirname(__file__), '..')))
from app.pipeline import moderate
from app.normalize import normalize_text
from app.tier1 import check_tier1  # Moved this out of the loop

def run_evaluation():
    print("Models loaded! Loading test data...")
    try:
        df = pd.read_csv("../data/test_chat_full.csv")
    except FileNotFoundError:
        print("Error: data/test_chat_full.csv not found.")
        return

    results = []
    
    print("Running pipeline evaluation on ~200 rows...\n")
    for _, row in df.iterrows():
        # Standard Pipeline Run
        mod_result = moderate(row['text'])
        
        # Ablation Run (Disable Normalizer)
        tier1_raw_hit, _ = check_tier1(row['text'])
        
        results.append({
            "text": row['text'],
            "true_label": row['label'],
            "decision": mod_result['decision'],
            "tier_resolved": mod_result['tier'],
            "tier1_latency": mod_result['latency_ms'].get('tier1', 0),
            "tier2_latency": mod_result['latency_ms'].get('tier2', 0),
            "caught_without_norm": bool(tier1_raw_hit)
        })

    res_df = pd.DataFrame(results)

    # 1. Pipeline Resolution Metrics
    tier1_resolutions = len(res_df[res_df['tier_resolved'] == 1])
    total_messages = len(res_df)
    print(f"--- Routing Efficiency ---")
    print(f"Resolved at Tier 1 (Fast Path): {tier1_resolutions}/{total_messages} ({(tier1_resolutions/total_messages)*100:.1f}%)")
    
    # 2. Latency Metrics (Median and p95)
    t1_lats = res_df['tier1_latency'].values
    t2_lats = res_df[res_df['tier_resolved'] == 2]['tier2_latency'].values

    print(f"\n--- Latency Metrics ---")
    print(f"Tier 1 (Regex/Sets) -> Median: {np.median(t1_lats):.1f}ms | p95: {np.percentile(t1_lats, 95):.1f}ms")
    if len(t2_lats) > 0:
        print(f"Tier 2 (RoBERTa)    -> Median: {np.median(t2_lats):.1f}ms | p95: {np.percentile(t2_lats, 95):.1f}ms")

    # 3. Stage 1 Ablation Study
    print(f"\n--- Stage 1 Normalization Ablation ---")
    scams_and_abuse = res_df[res_df['true_label'].isin(['scam', 'abuse'])]
    
    caught_with_norm = len(scams_and_abuse[scams_and_abuse['tier_resolved'] == 1])
    caught_without_norm = scams_and_abuse['caught_without_norm'].sum()
    
    print(f"Malicious items caught by Tier 1 WITH normalizer:    {caught_with_norm}")
    print(f"Malicious items caught by Tier 1 WITHOUT normalizer: {caught_without_norm}")
    print(f"Improvement from Stage 1: +{caught_with_norm - caught_without_norm} detections")

if __name__ == "__main__":
    run_evaluation()