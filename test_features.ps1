# ConMod Discord Clone & Content Moderation System Comprehensive Test Suite
Write-Host "================================================================================" -ForegroundColor Cyan
Write-Host " RUNNING CONMOD COMPREHENSIVE AUTOMATED QA & INTEGRATION TEST SUITE " -ForegroundColor Cyan
Write-Host "================================================================================" -ForegroundColor Cyan

$baseUrl = "http://localhost:8080"
$passCount = 0
$failCount = 0

function Assert-Test($condition, $testName, $detail = "") {
    if ($condition) {
        Write-Host " [PASS] $testName" -ForegroundColor Green
        if ($detail) { Write-Host "        $detail" -ForegroundColor DarkGray }
        $script:passCount++
    } else {
        Write-Host " [FAIL] $testName" -ForegroundColor Red
        if ($detail) { Write-Host "        $detail" -ForegroundColor Red }
        $script:failCount++
    }
}

try {
    # -------------------------------------------------------------
    # Test 1: Health & Guild Structure
    # -------------------------------------------------------------
    Write-Host "`n>>> [1/15] Testing Guild & Channels Retrieval..." -ForegroundColor Yellow
    $guild = Invoke-RestMethod -Uri "$baseUrl/api/guild" -Method Get
    Assert-Test ($guild.id -eq "guild-conmod") "Guild ID is 'guild-conmod'"
    Assert-Test ($guild.channels.Count -ge 4) "All 4 standard channels exist"
    
    $genChannel = $guild.channels | Where-Object { $_.id -eq "ch-general" }
    $logsChannel = $guild.channels | Where-Object { $_.id -eq "ch-logs" }
    Assert-Test ($genChannel -ne $null) "Channel #general exists"
    Assert-Test ($logsChannel.type -eq "AUDIT_LOGS") "Channel #🛡️-moderation-logs is AUDIT_LOGS type"

    # -------------------------------------------------------------
    # Test 2: Channel Messages Retrieval
    # -------------------------------------------------------------
    Write-Host "`n>>> [2/15] Testing Initial Messages in #general..." -ForegroundColor Yellow
    $messages = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages?channelId=ch-general" -Method Get
    Assert-Test ($messages.messages.Count -ge 2) "Initial welcome & tips messages loaded"

    # -------------------------------------------------------------
    # Test 3: Post Clean Message (Accept < 0.50)
    # -------------------------------------------------------------
    Write-Host "`n>>> [3/15] Testing Clean Message Posting..." -ForegroundColor Yellow
    $cleanBody = @{
        channelId = "ch-general"
        content = "Good afternoon everyone! Excited to test the new moderation system."
        username = "QA_Tester"
        avatarColor = "#5865F2"
    } | ConvertTo-Json
    $cleanRes = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages" -Method Post -Body $cleanBody -ContentType "application/json"
    Assert-Test ($cleanRes.success -eq $true) "Clean message posted successfully"
    Assert-Test ($cleanRes.verdict.status -eq "ACCEPT") "Verdict status is ACCEPT"
    Assert-Test ($cleanRes.reviewPending -eq $false) "Clean message does NOT trigger reviewPending"

    # -------------------------------------------------------------
    # Test 4: Insult AutoMod Block (>= 0.944)
    # -------------------------------------------------------------
    Write-Host "`n>>> [4/15] Testing Insult Block Threshold (>= 0.944)..." -ForegroundColor Yellow
    $insultBody = @{
        channelId = "ch-general"
        content = "You are an absolute foolish idiot and a total loser."
        username = "MaliciousUser1"
        avatarColor = "#ED4245"
    } | ConvertTo-Json
    $insultRes = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages" -Method Post -Body $insultBody -ContentType "application/json"
    Assert-Test ($insultRes.success -eq $false) "Insult message was BLOCKED"
    Assert-Test ($insultRes.verdict.status -eq "REJECT") "Verdict status is REJECT"
    Assert-Test ($insultRes.verdict.scores.insult -ge 0.944) "Insult score >= 0.944 block threshold"

    # -------------------------------------------------------------
    # Test 5: Threat AutoMod Block (>= 0.950)
    # -------------------------------------------------------------
    Write-Host "`n>>> [5/15] Testing Threat Block Threshold (>= 0.950)..." -ForegroundColor Yellow
    $threatBody = @{
        channelId = "ch-general"
        content = "I will kill you and hunt you down."
        username = "MaliciousUser2"
        avatarColor = "#ED4245"
    } | ConvertTo-Json
    $threatRes = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages" -Method Post -Body $threatBody -ContentType "application/json"
    Assert-Test ($threatRes.success -eq $false) "Threat message was BLOCKED"
    Assert-Test ($threatRes.verdict.status -eq "REJECT") "Verdict status is REJECT"
    Assert-Test ($threatRes.verdict.scores.threat -ge 0.950) "Threat score >= 0.950 block threshold"

    # -------------------------------------------------------------
    # Test 6: Toxic AutoMod Block (>= 0.990)
    # -------------------------------------------------------------
    Write-Host "`n>>> [6/15] Testing Toxic Block Threshold (>= 0.990)..." -ForegroundColor Yellow
    $toxicBody = @{
        channelId = "ch-general"
        content = "You are a toxic piece of shit, go to hell."
        username = "MaliciousUser3"
        avatarColor = "#ED4245"
    } | ConvertTo-Json
    $toxicRes = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages" -Method Post -Body $toxicBody -ContentType "application/json"
    Assert-Test ($toxicRes.success -eq $false) "Toxic message was BLOCKED"
    Assert-Test ($toxicRes.verdict.status -eq "REJECT") "Verdict status is REJECT"
    Assert-Test ($toxicRes.verdict.scores.toxic -ge 0.990) "Toxic score >= 0.990 block threshold"

    # -------------------------------------------------------------
    # Test 7: Phishing / Scam Tier 1 Fast-Path
    # -------------------------------------------------------------
    Write-Host "`n>>> [7/15] Testing Tier 1 Fast-Path Scam Detection..." -ForegroundColor Yellow
    $phishBody = @{
        channelId = "ch-general"
        content = "Claim free Discord Nitro right now at bit.ly/free-nitro"
        username = "ScamBot"
        avatarColor = "#9B59B6"
    } | ConvertTo-Json
    $phishRes = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages" -Method Post -Body $phishBody -ContentType "application/json"
    Assert-Test ($phishRes.success -eq $false) "Scam message was BLOCKED"
    Assert-Test ($phishRes.verdict.tier -eq "tier1") "Evaluated via Tier 1 fast-path"

    # -------------------------------------------------------------
    # Test 8: Moderator Review Queue - Enqueue Item (0.50 <= score < block)
    # -------------------------------------------------------------
    Write-Host "`n>>> [8/15] Testing Moderator Review Queue Holding (Borderline Language)..." -ForegroundColor Yellow
    $reviewBody = @{
        channelId = "ch-general"
        content = "Shut up you annoying fool, get out of here."
        username = "BorderlineUser"
        avatarColor = "#FEE75C"
    } | ConvertTo-Json
    $reviewRes = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages" -Method Post -Body $reviewBody -ContentType "application/json"
    Assert-Test ($reviewRes.reviewPending -eq $true) "Message triggered reviewPending = true"
    Assert-Test ($reviewRes.verdict.status -eq "REVIEW") "Verdict is REVIEW"
    Assert-Test ($reviewRes.reviewId -ne $null) "Received reviewId: $($reviewRes.reviewId)"
    $reviewIdToApprove = $reviewRes.reviewId

    # -------------------------------------------------------------
    # Test 9: Fetch Moderator Review Queue for JavaFX Desktop App
    # -------------------------------------------------------------
    Write-Host "`n>>> [9/15] Testing GET /api/moderation/queue for Desktop App..." -ForegroundColor Yellow
    $queue = Invoke-RestMethod -Uri "$baseUrl/api/moderation/queue?status=PENDING" -Method Get
    Assert-Test ($queue.pendingCount -ge 1) "Pending items count >= 1"
    $queuedItem = $queue.items | Where-Object { $_.id -eq $reviewIdToApprove }
    Assert-Test ($queuedItem -ne $null) "Enqueued item found in review queue"
    Assert-Test ($queuedItem.message.content -match "Shut up") "Review item contains message text"
    Assert-Test ($queuedItem.verdict.scores.insult -ge 0.50) "Category score is in review range"

    # -------------------------------------------------------------
    # Test 10: Moderator Desktop Action - APPROVE
    # -------------------------------------------------------------
    Write-Host "`n>>> [10/15] Testing Desktop Moderator Action: APPROVE..." -ForegroundColor Yellow
    $approveBody = @{
        reviewId = $reviewIdToApprove
        action = "APPROVE"
        moderator = "Admin_Alex"
        note = "Mild banter permitted in general chat"
    } | ConvertTo-Json
    $approveRes = Invoke-RestMethod -Uri "$baseUrl/api/moderation/review" -Method Post -Body $approveBody -ContentType "application/json"
    Assert-Test ($approveRes.success -eq $true) "Review item approved successfully"
    Assert-Test ($approveRes.item.status -eq "APPROVED") "Status updated to APPROVED"

    # Verify approved message is now visible in #general channel
    $genMsgs = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages?channelId=ch-general" -Method Get
    $approvedMsg = $genMsgs.messages | Where-Object { $_.content -match "Shut up you annoying fool" }
    Assert-Test ($approvedMsg -ne $null) "Approved message is now published in #general"
    Assert-Test ($approvedMsg.status -eq "APPROVED") "Message status is APPROVED"

    # -------------------------------------------------------------
    # Test 11: Moderator Desktop Action - REJECT
    # -------------------------------------------------------------
    Write-Host "`n>>> [11/15] Testing Desktop Moderator Action: REJECT..." -ForegroundColor Yellow
    # Create second review item
    $review2Body = @{
        channelId = "ch-general"
        content = "I will fight you after school and beat you up."
        username = "HostileUser"
        avatarColor = "#EB459E"
    } | ConvertTo-Json
    $review2Res = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages" -Method Post -Body $review2Body -ContentType "application/json"
    $reviewIdToReject = $review2Res.reviewId
    Assert-Test ($review2Res.reviewPending -eq $true) "Second item queued with reviewId: $reviewIdToReject"

    $rejectBody = @{
        reviewId = $reviewIdToReject
        action = "REJECT"
        moderator = "Admin_Alex"
        note = "Physical confrontation threat rejected"
    } | ConvertTo-Json
    $rejectRes = Invoke-RestMethod -Uri "$baseUrl/api/moderation/review" -Method Post -Body $rejectBody -ContentType "application/json"
    Assert-Test ($rejectRes.success -eq $true) "Review item rejected successfully"
    Assert-Test ($rejectRes.item.status -eq "REJECTED") "Status updated to REJECTED"

    # Verify rejected message is NOT in #general channel
    $genMsgsAfter = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages?channelId=ch-general" -Method Get
    $rejectedMsg = $genMsgsAfter.messages | Where-Object { $_.content -match "I will fight you" }
    Assert-Test ($rejectedMsg -eq $null) "Rejected message was NOT posted to #general"

    # -------------------------------------------------------------
    # Test 12: Audit Logs Verification
    # -------------------------------------------------------------
    Write-Host "`n>>> [12/15] Testing Audit Log Entries in #🛡️-moderation-logs..." -ForegroundColor Yellow
    $auditLogs = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages?channelId=ch-logs" -Method Get
    $dropLogs = @($auditLogs.messages | Where-Object { $_.content -match "AutoMod Intercept" })
    $approveLogs = @($auditLogs.messages | Where-Object { $_.content -match "Moderator Approved" })
    $rejectLogs = @($auditLogs.messages | Where-Object { $_.content -match "Moderator Rejected" })
    Assert-Test ($dropLogs.Count -ge 3) "AutoMod Intercept drop incidents logged ($($dropLogs.Count))"
    Assert-Test ($approveLogs.Count -ge 1) "Moderator approval audit logged ($($approveLogs.Count))"
    Assert-Test ($rejectLogs.Count -ge 1) "Moderator rejection audit logged ($($rejectLogs.Count))"

    # -------------------------------------------------------------
    # Test 13: Image Upload & Attachment Flow
    # -------------------------------------------------------------
    Write-Host "`n>>> [13/15] Testing Media Upload & Unmoderated Pass-Through..." -ForegroundColor Yellow
    $sampleImageBytes = [System.Text.Encoding]::UTF8.GetBytes("PNG_SAMPLE_HEADER_BINARY_DATA_TEST")
    $uploadRes = Invoke-RestMethod -Uri "$baseUrl/api/upload" -Method Post -Body $sampleImageBytes -ContentType "image/png"
    Assert-Test ($uploadRes.url -match "^/uploads/img_") "Image uploaded with public URL: $($uploadRes.url)"
    Assert-Test ($uploadRes.isImage -eq $true) "Attachment is marked as image"

    # Post image-only message
    $imgOnlyBody = @{
        channelId = "ch-media"
        content = ""
        username = "Photographer"
        avatarColor = "#57F287"
        attachment = $uploadRes
    } | ConvertTo-Json
    $imgOnlyRes = Invoke-RestMethod -Uri "$baseUrl/api/channels/messages" -Method Post -Body $imgOnlyBody -ContentType "application/json"
    Assert-Test ($imgOnlyRes.success -eq $true) "Image-only message posted successfully"
    Assert-Test ($imgOnlyRes.verdict.tier -eq "image_unmoderated") "Image bypasses moderation policy as specified"

    # -------------------------------------------------------------
    # Test 14: Moderation Policy & Thresholds Matrix API
    # -------------------------------------------------------------
    Write-Host "`n>>> [14/15] Testing Thresholds Matrix API..." -ForegroundColor Yellow
    $thresholds = Invoke-RestMethod -Uri "$baseUrl/api/thresholds" -Method Get
    Assert-Test ($thresholds.matrix.Count -eq 4) "All 4 moderation categories present in policy matrix"
    $toxicThresh = $thresholds.matrix | Where-Object { $_.category -eq "Toxic" }
    Assert-Test ($toxicThresh.rejectMin -eq 0.99) "Toxic reject minimum is exactly 0.99"
    Assert-Test ($thresholds.imagePolicy.moderated -eq $false) "Image policy specifies unmoderated pass-through"

    # -------------------------------------------------------------
    # Test 15: System Statistics API
    # -------------------------------------------------------------
    Write-Host "`n>>> [15/15] Testing Live Statistics for JavaFX Desktop Dashboard..." -ForegroundColor Yellow
    $stats = Invoke-RestMethod -Uri "$baseUrl/api/moderation/stats" -Method Get
    Assert-Test ($stats.totalScanned -ge 8) "Total scanned count: $($stats.totalScanned)"
    Assert-Test ($stats.totalBlocked -ge 4) "Total blocked count: $($stats.totalBlocked)"
    Assert-Test ($stats.approvedByModerator -ge 1) "Approved by moderator: $($stats.approvedByModerator)"
    Assert-Test ($stats.rejectedByModerator -ge 1) "Rejected by moderator: $($stats.rejectedByModerator)"

} catch {
    Write-Host "[EXCEPTION] $($_.Exception.Message)" -ForegroundColor Red
    $failCount++
}

Write-Host "`n================================================================================" -ForegroundColor Cyan
Write-Host " TEST RUN COMPLETE: $passCount Passed, $failCount Failed" -ForegroundColor $(if ($failCount -eq 0) { "Green" } else { "Red" })
Write-Host "================================================================================" -ForegroundColor Cyan

if ($failCount -gt 0) { exit 1 } else { exit 0 }
