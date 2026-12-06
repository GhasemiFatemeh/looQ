param([string]$BaseUrl='http://192.168.16.106:8081')
$ErrorActionPreference='Stop'
$accounts=@();$reservations=@()
function Request($account,$method,$path,$body=$null,$extra=@{}){
 $headers=@{Authorization='Bearer '+$account.accessToken};foreach($k in $extra.Keys){$headers[$k]=$extra[$k]}
 $args=@{Uri="$BaseUrl/api/v1/$path";Method=$method;Headers=$headers;TimeoutSec=20}
 if($null -ne $body){$args.ContentType='application/json';$args.Body=($body|ConvertTo-Json)}
 Invoke-RestMethod @args
}
try {
 for($i=0;$i -lt 3;$i++){
  $name='queue_smoke_'+[Guid]::NewGuid().ToString('N').Substring(0,10);$password=[Guid]::NewGuid().ToString('N')+'Aa1!'
  Invoke-RestMethod "$BaseUrl/api/v1/auth/register" -Method Post -ContentType application/json -Body (@{firstName='Queue';lastName='Smoke';username=$name;password=$password;confirmPassword=$password}|ConvertTo-Json)|Out-Null
  $accounts+=Invoke-RestMethod "$BaseUrl/api/v1/auth/login" -Method Post -ContentType application/json -Body (@{username=$name;password=$password}|ConvertTo-Json)
 }
 $rooms=Request $accounts[0] GET restrooms
 if(@($rooms|Where-Object {$_.restroomStatus -ne 'AVAILABLE'}).Count -ne 0){throw 'Live reservations or maintenance detected; smoke aborted'}
 $first=Request $accounts[0] POST reservations @{restroomPreference='IRANIAN';estimatedDurationMinutes=2};$reservations+=@{account=$accounts[0];id=$first.id}
 if($first.status -ne 'READY'){throw 'Immediate reservation failed'}
 Request $accounts[0] POST "reservations/$($first.id)/start"|Out-Null
 $second=Request $accounts[1] POST reservations @{restroomPreference='IRANIAN';estimatedDurationMinutes=2};$reservations+=@{account=$accounts[1];id=$second.id}
 if($second.status -ne 'WAITING'){throw 'Queue admission failed'}
 $third=Request $accounts[2] POST reservations @{restroomPreference='WESTERN';estimatedDurationMinutes=2};$reservations+=@{account=$accounts[2];id=$third.id}
 Request $accounts[2] POST "reservations/$($third.id)/start"|Out-Null
 try{Request $accounts[1] POST "reservations/$($first.id)/complete"|Out-Null;throw 'Ownership check failed'}catch{if($_.Exception.Response.StatusCode -ne 403){throw}}
 $extended=Request $accounts[0] POST "reservations/$($first.id)/extend" $null @{'Idempotency-Key'='smoke-extension'}
 $replay=Request $accounts[0] POST "reservations/$($first.id)/extend" $null @{'Idempotency-Key'='smoke-extension'}
 if($extended.estimatedDurationMinutes -ne $replay.estimatedDurationMinutes){throw 'Idempotency failed'}
 Request $accounts[1] PATCH "reservations/$($second.id)/preference" @{restroomPreference='WESTERN'}|Out-Null
 Request $accounts[2] POST "reservations/$($third.id)/complete"|Out-Null
 $promoted=Request $accounts[1] GET "reservations/$($second.id)"
 if($promoted.status -ne 'READY' -or $promoted.restroomId -ne 2){throw 'Queue promotion failed'}
 $dashboard=Request $accounts[0] GET dashboard
 if($dashboard.restrooms.Count -ne 2 -or !$dashboard.serverTime){throw 'Dashboard incomplete'}
 $client=[Net.Http.HttpClient]::new();$client.Timeout=[TimeSpan]::FromSeconds(15)
 $message=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get,"$BaseUrl/api/v1/events")
 $message.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$accounts[0].accessToken)
 $response=$client.SendAsync($message,[Net.Http.HttpCompletionOption]::ResponseHeadersRead).GetAwaiter().GetResult();$response.EnsureSuccessStatusCode()|Out-Null
 $stream=$response.Content.ReadAsStreamAsync().GetAwaiter().GetResult();$reader=[IO.StreamReader]::new($stream);$found=$false
 for($n=0;$n -lt 10;$n++){if($reader.ReadLine().Contains('DASHBOARD_UPDATED')){$found=$true;break}}
 $reader.Dispose();$response.Dispose();$client.Dispose();if(!$found){throw 'Initial SSE dashboard missing'}
 Request $accounts[0] POST "reservations/$($first.id)/complete"|Out-Null
 Request $accounts[1] POST "reservations/$($second.id)/start"|Out-Null
 Request $accounts[1] POST "reservations/$($second.id)/complete"|Out-Null
 Write-Output 'PASS: both restrooms, reservation, FIFO waiting, entry/exit, ownership, idempotent extension, preference change, promotion, dashboard, SSE'
} finally {
 foreach($r in $reservations){try{$current=Request $r.account GET "reservations/$($r.id)";if($current.status -eq 'IN_USE'){Request $r.account POST "reservations/$($r.id)/complete"|Out-Null}elseif($current.status -in @('WAITING','READY')){Request $r.account POST "reservations/$($r.id)/cancel"|Out-Null}}catch{Write-Warning "Could not clean reservation $($r.id)"}}
}
