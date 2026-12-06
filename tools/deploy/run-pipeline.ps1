param([string]$JenkinsUrl='http://192.168.16.106:8080',[switch]$ReuseSource)
$ErrorActionPreference='Stop'
$credential=Get-Credential -UserName admin -Message 'Jenkins credentials (never stored in source)'
$pair=$credential.UserName+':'+$credential.GetNetworkCredential().Password
$headers=@{Authorization='Basic '+[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($pair))}
$crumb=Invoke-RestMethod "$JenkinsUrl/crumbIssuer/api/json" -Headers $headers -SessionVariable session
$headers[$crumb.crumbRequestField]=$crumb.crumb
$job="$JenkinsUrl/job/restroom-queue-api"
Invoke-WebRequest "$job/build" -Method Post -Headers $headers -WebSession $session|Out-Null
Write-Output "Started $job (Git checkout of backend and frontend)"

