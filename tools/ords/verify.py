import os,json,base64,urllib.request
origin=os.environ['ORDS_TEST_URL']
header='Basic '+base64.b64encode(('FATEMEH:'+os.environ['ORDS_EDITOR_PASSWORD']).encode()).decode()

# The login page and SQL API can work even while the worksheet is disabled.
for path in ['/ords/sql-developer', '/ords/fatemeh/_sdw/?nav=worksheet']:
 request=urllib.request.Request(origin+path,headers={'Authorization':header})
 with urllib.request.urlopen(request,timeout=30) as response:
  page=response.read().decode('utf-8')
  assert response.status == 200, 'Database Actions page unavailable'
  assert 'The service is disabled in this environment' not in page, 'Database Actions is disabled'
def sql(statement):
 request=urllib.request.Request(origin+'/ords/fatemeh/_/sql',data=json.dumps({'statementText':statement}).encode(),headers={'Authorization':header,'Content-Type':'application/json'},method='POST')
 with urllib.request.urlopen(request,timeout=30) as response:
  result=json.load(response)
  assert 'items' in result, 'Unexpected SQL API response'
  for item in result['items']:
   if item.get('errorCode',0): raise RuntimeError('Database error code '+str(item['errorCode']))
   if 'errorDetails' in item: raise RuntimeError('Database operation rejected: '+str(item['errorDetails']))
  return result
for view in ['USERS','RESTROOMS','RESERVATIONS','AUDIT_HISTORY']:
 sql('select count(*) from '+view)
# UPDATE privilege verified without changing any production row.
sql('update USERS set first_name=first_name where 1=0')
sql('update RESTROOMS set name=name where 1=0')
sql('update RESERVATIONS set estimated_duration_minutes=estimated_duration_minutes where 1=0')
print('PASS: Database Actions worksheet, ORDS authentication, four project views and UPDATE permissions (zero rows changed)')

