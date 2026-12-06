param([string]$BaseUrl='http://192.168.16.106:8081')
$ErrorActionPreference='Stop'
$user='smoke_'+[Guid]::NewGuid().ToString('N').Substring(0,12)
$password=[Guid]::NewGuid().ToString('N')+'Aa1!'
function Post($path,$body,$headers=@{}) {Invoke-RestMethod "$BaseUrl/api/v1/auth/$path" -Method Post -ContentType application/json -Body ($body | ConvertTo-Json) -Headers $headers -TimeoutSec 20}
$registration=Post register @{firstName='Deployment';lastName='Smoke';username=$user;password=$password;confirmPassword=$password;role='ADMIN'}
if($registration.ROLE -ne 'USER'){throw 'Registration role verification failed'}
$login=Post login @{username=$user.ToUpperInvariant();password=$password}
$auth=@{Authorization='Bearer '+$login.accessToken}
$me=Invoke-RestMethod "$BaseUrl/api/v1/auth/me" -Headers $auth -TimeoutSec 20
if($me.USERNAME -ne $user){throw 'Current-user mismatch'}
$rotation=Post refresh @{refreshToken=$login.refreshToken}
try {Post refresh @{refreshToken=$login.refreshToken} | Out-Null;throw 'Consumed refresh token was accepted'}catch{if($_.Exception.Response.StatusCode -ne 401){throw}}
Post logout @{} @{Authorization='Bearer '+$rotation.accessToken} | Out-Null
try {Post refresh @{refreshToken=$rotation.refreshToken} | Out-Null;throw 'Revoked refresh token was accepted'}catch{if($_.Exception.Response.StatusCode -ne 401){throw}}
Write-Output 'PASS: registration, USER role enforcement, normalized login, me, rotation, replay rejection, logout revocation'
Write-Output "Dedicated smoke account: $user (no reservations created)"
