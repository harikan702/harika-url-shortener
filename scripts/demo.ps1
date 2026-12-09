param([string]$BaseUrl = 'http://localhost:8080')
$ErrorActionPreference = 'Stop'
function Auth([string]$User, [string]$Password) {
    return @{Authorization = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("${User}:$Password"))}
}
$authorPassword = if ($env:AUTHOR_PASSWORD) { $env:AUTHOR_PASSWORD } else { 'local-author-change-me' }
$reviewerPassword = if ($env:REVIEWER_PASSWORD) { $env:REVIEWER_PASSWORD } else { 'local-reviewer-change-me' }
$author = Auth 'author' $authorPassword
$reviewer = Auth 'reviewer' $reviewerPassword
function Api([string]$Path, $Body, $Headers = $author) {
    $parameters = @{Uri="$BaseUrl/api$Path"; Method='Post'; Headers=$Headers; ContentType='application/json'}
    if ($null -ne $Body) { $parameters.Body = $Body | ConvertTo-Json -Depth 20 }
    Invoke-RestMethod @parameters
}
function Complete($Run) {
    for ($step = 0; $step -lt 20; $step++) {
        Write-Host "$($Run.id) revision $($Run.revision): $($Run.state) $($Run.pendingApproval)"
        if ($Run.state -eq 'RELEASED') { return $Run }
        if ($Run.state -in @('FAILED', 'STOPPED')) { throw "Workflow stopped: $($Run.state)" }
        if ($Run.state -eq 'WAITING_APPROVAL') {
            Write-Host ($Run.artifacts | ConvertTo-Json -Depth 10)
            $answer = Read-Host "Review these artifacts. Type approve for $($Run.pendingApproval), or anything else to stop"
            if ($answer -ne 'approve') { throw 'Approval not granted. The run remains paused.' }
            $Run = Api "/runs/$($Run.id)/approve" @{revision=$Run.revision; gate=$Run.pendingApproval; reason='Reviewed during local demonstration'} $reviewer
        } else { $Run = Api "/runs/$($Run.id)/advance" $null }
    }
    throw 'Demo step budget exceeded.'
}
$link = Api '/links' @{destination='https://example.com/guide'}
Write-Host "Short URL: $($link.shortUrl)"
$greenfield = Complete (Api '/runs' @{scenario='GREENFIELD'; requirement='Build a shortener component with redirects and click counts'; injectedTestFailures=1})
$brownfield = Complete (Api '/runs' @{scenario='BROWNFIELD'; requirement='Add expiration; reject at the exact expiry boundary'; expiry=$true; baselineRunId=$greenfield.id})
$ambiguous = Api '/runs' @{scenario='AMBIGUOUS'; requirement='Prevent abuse'}
Write-Host "Ambiguous run paused: $($ambiguous.state)"
$ambiguous = Api "/runs/$($ambiguous.id)/clarify" @{answer='Block malware.test and its subdomains. Do not crawl target URLs.'; blockedHosts=@('malware.test')}
$ambiguous = Complete $ambiguous
Write-Host "Greenfield: $($greenfield.id)"
Write-Host "Brownfield: $($brownfield.id)"
Write-Host "Ambiguous: $($ambiguous.id)"
Invoke-RestMethod -Uri "$BaseUrl/api/runs/metrics" -Headers $author | Format-List
