import { describe, it, expect } from 'vitest'
import { parseImportText, buildPostmanCollection, buildOpenApi3, buildOpsToolBackup } from '../src/apiFormats.js'
import yaml from 'js-yaml'

describe('apiFormats importers', () => {
  it('Postman Collection v2.1 (folders, auth, bodies)', () => {
    const postman = {
      info: { name: 'demo', schema: 'https://schema.getpostman.com/json/collection/v2.1.0/collection.json' },
      auth: { type: 'bearer', bearer: [{ key: 'token', value: 'col-token' }] },
      item: [
        {
          name: '用户',
          item: [
            { name: '查询用户', request: { method: 'GET', header: [{ key: 'X-Trace', value: '1' }], url: { raw: 'https://api.example.com/users?page=1', host: ['api', 'example', 'com'], path: ['users'], query: [{ key: 'page', value: '1' }, { key: 'size', value: '10' }] } } },
            { name: '创建用户', request: { method: 'POST', header: [{ key: 'Content-Type', value: 'application/json' }], body: { mode: 'raw', raw: '{"name":"tom"}', options: { raw: { language: 'json' } } }, url: 'https://api.example.com/users' } }
          ]
        },
        { name: '登录', request: { method: 'POST', header: [], body: { mode: 'urlencoded', urlencoded: [{ key: 'user', value: 'a' }, { key: 'pwd', value: 'b' }] }, url: 'https://api.example.com/login', auth: { type: 'none' } } }
      ]
    }
    const r = parseImportText(JSON.stringify(postman), 'demo.postman_collection.json')
    expect(r.format).toBe('postman')
    expect(r.items.length).toBe(3)
    expect(r.groups).toEqual(['默认', '用户'])
    const u = r.items.find((i) => i.name === '查询用户')
    expect(u.group).toBe('用户')
    expect(u.request.url).toBe('https://api.example.com/users')
    expect(u.request.params.length).toBe(2)
    expect(u.request.auth.type).toBe('bearer')
    const c = r.items.find((i) => i.name === '创建用户')
    expect(c.request.bodyType).toBe('json')
    expect(c.request.body).toBe('{"name":"tom"}')
    const login = r.items.find((i) => i.name === '登录')
    expect(login.request.bodyType).toBe('form-urlencoded')
    expect(login.request.formFields.length).toBe(2)
  })

  it('OpenAPI 3 YAML (servers, path params, requestBody)', () => {
    const oasYaml = `openapi: 3.0.3
info:
  title: Pet API
  version: 1.0.0
servers:
  - url: https://pet.example.com/v1
tags:
  - name: pet
paths:
  /pets/{petId}:
    get:
      tags: [pet]
      summary: 获取宠物
      parameters:
        - name: petId
          in: path
          required: true
          schema: { type: string, example: "123" }
        - name: verbose
          in: query
          schema: { type: boolean, default: true }
      responses:
        '200': { description: OK }
    post:
      tags: [pet]
      operationId: updatePet
      requestBody:
        content:
          application/json:
            schema:
              type: object
              properties:
                name: { type: string, example: "旺财" }
                age: { type: integer, example: 3 }
      responses:
        '200': { description: OK }
`
    const r = parseImportText(oasYaml, 'openapi.yaml')
    expect(r.format).toBe('openapi3')
    expect(r.items.length).toBe(2)
    const g = r.items.find((i) => i.request.method === 'GET')
    expect(g.request.url).toBe('https://pet.example.com/v1/pets/{{petId}}')
    expect(g.request.params[0].key).toBe('verbose')
    expect(g.request.params[0].value).toBe('true')
    const p = r.items.find((i) => i.request.method === 'POST')
    expect(p.name).toBe('updatePet')
    expect(p.request.bodyType).toBe('json')
    expect(JSON.parse(p.request.body)).toEqual({ name: '旺财', age: 3 })
  })

  it('Swagger 2.0 (host/basePath, body schema, apiKey)', () => {
    const swagger = {
      swagger: '2.0',
      host: 'sw.example.com',
      basePath: '/api',
      schemes: ['https'],
      consumes: ['application/json'],
      securityDefinitions: { key: { type: 'apiKey', name: 'X-Key', in: 'header' } },
      paths: {
        '/orders/{id}': {
          post: {
            tags: ['订单'],
            summary: '更新订单',
            security: [{ key: [] }],
            parameters: [
              { name: 'id', in: 'path', required: true, type: 'string', default: '1' },
              { name: 'q', in: 'query', type: 'string', example: 'abc' },
              { name: 'body', in: 'body', schema: { type: 'object', properties: { status: { type: 'string', enum: ['PAID', 'NEW'] } } } }
            ],
            responses: { '200': { description: 'OK' } }
          }
        }
      }
    }
    const r = parseImportText(JSON.stringify(swagger), 'swagger.json')
    expect(r.format).toBe('swagger2')
    expect(r.items[0].request.url).toBe('https://sw.example.com/api/orders/{{id}}')
    expect(r.items[0].request.auth.type).toBe('apikey')
    expect(r.items[0].request.auth.apiKeyName).toBe('X-Key')
    expect(JSON.parse(r.items[0].request.body).status).toBe('PAID')
  })

  it('YApi JSON array', () => {
    const yapi = [{ name: 'YApi 登录', path: '/yapi/login/{uid}', method: 'POST', catname: '账号', req_query: [{ name: 'from', example: 'web' }], req_headers: [{ name: 'X-A', value: '1' }], req_body_type: 'json', req_body_other: '{"u":"x"}' }]
    const r = parseImportText(JSON.stringify(yapi), 'yapi.json')
    expect(r.format).toBe('yapi')
    expect(r.items[0].request.url).toBe('/yapi/login/{{uid}}')
    expect(r.items[0].request.params[0].value).toBe('web')
    expect(r.items[0].request.bodyType).toBe('json')
  })

  it('HAR entries', () => {
    const har = {
      log: {
        entries: [
          { request: { method: 'GET', url: 'https://h.com/a/b?x=1', headers: [{ name: ':authority', value: 'h.com' }, { name: 'X-H', value: 'v' }] } },
          { request: { method: 'POST', url: 'https://h.com/a/b', headers: [], postData: { mimeType: 'application/json', text: '{"a":1}' } } }
        ]
      }
    }
    const r = parseImportText(JSON.stringify(har), 'x.har')
    expect(r.format).toBe('har')
    expect(r.items.length).toBe(2)
    expect(r.items[0].request.params[0].key).toBe('x')
    expect(r.items[0].request.headers.length).toBe(1)
    expect(r.items[1].request.bodyType).toBe('json')
  })

  it('Insomnia export', () => {
    const ins = {
      _type: 'export',
      resources: [
        { _id: 'f1', _type: 'request_group', parentId: 'wrk', name: '订单' },
        { _id: 'r1', _type: 'request', parentId: 'f1', name: '列表', method: 'GET', url: '{{ _.base_url }}/orders', headers: [{ name: 'X-I', value: '1' }], parameters: [{ name: 'p', value: '2' }], authentication: { type: 'bearer', token: 't' } },
        { _id: 'r2', _type: 'request', parentId: 'wrk', name: '提交', method: 'POST', url: 'https://i.com/submit', body: { mimeType: 'application/x-www-form-urlencoded', params: [{ name: 'k', value: 'v' }] } }
      ]
    }
    const r = parseImportText(JSON.stringify(ins), 'insomnia.json')
    expect(r.format).toBe('insomnia')
    expect(r.items.length).toBe(2)
    expect(r.items[0].group).toBe('订单')
    expect(r.items[0].request.url).toBe('{{base_url}}/orders')
    expect(r.items[0].request.auth.type).toBe('bearer')
    expect(r.items[1].request.bodyType).toBe('form-urlencoded')
  })

  it('unknown format and invalid YAML throw friendly errors', () => {
    expect(() => parseImportText('{"foo":1}', 'x.json')).toThrow(/无法识别/)
    expect(() => parseImportText('a: [', 'x.yaml')).toThrow(/YAML/)
  })
})

describe('apiFormats exporters roundtrip', () => {
  const groups = ['默认', '用户', '订单']
  const items = [
    { name: '查询用户', group: '用户', tags: [], request: { method: 'GET', url: 'https://api.example.com/users', params: [{ key: 'page', value: '1', enabled: true }], headers: [{ key: 'X-Trace', value: '1', enabled: true }], bodyType: 'none', body: '', formFields: [], auth: { type: 'bearer', token: 'tk' }, options: {} } },
    { name: '创建用户', group: '用户', tags: [], request: { method: 'POST', url: 'https://api.example.com/users', params: [], headers: [], bodyType: 'json', body: '{\n  "name": "tom"\n}', formFields: [], rawContentType: 'text/plain', auth: { type: 'none' }, options: {} } },
    { name: '表单', group: '订单', tags: [], request: { method: 'POST', url: 'https://api.example.com/orders', params: [], headers: [], bodyType: 'form-urlencoded', body: '', formFields: [{ key: 'a', value: '1', enabled: true }], rawContentType: 'text/plain', auth: { type: 'basic', username: 'u', password: 'p' }, options: {} } },
    { name: '根接口', group: '默认', tags: [], request: { method: 'DELETE', url: 'https://api.example.com/x/{{id}}', params: [], headers: [], bodyType: 'none', body: '', formFields: [], auth: { type: 'apikey', apiKeyName: 'X-Key', apiKeyValue: 'k', apiKeyIn: 'header' }, options: {} } }
  ]

  it('Postman export -> import', () => {
    const pm = buildPostmanCollection(groups, items)
    const r = parseImportText(JSON.stringify(pm), 'export.json')
    expect(r.items.length).toBe(4)
    expect(r.items.find((i) => i.name === '查询用户').request.params[0].key).toBe('page')
    expect(r.items.find((i) => i.name === '查询用户').request.auth.type).toBe('bearer')
    expect(r.items.find((i) => i.name === '创建用户').request.bodyType).toBe('json')
    expect(r.items.find((i) => i.name === '表单').request.bodyType).toBe('form-urlencoded')
  })

  it('OpenAPI 3 YAML export -> import', () => {
    const oasYaml = yaml.dump(buildOpenApi3(groups, items), { noRefs: true, lineWidth: -1 })
    const r = parseImportText(oasYaml, 'export.yaml')
    expect(r.format).toBe('openapi3')
    expect(r.items.length).toBe(4)
    expect(r.items.find((i) => i.name === '查询用户').request.params[0].key).toBe('page')
    expect(r.items.find((i) => i.name === '创建用户').request.bodyType).toBe('json')
    expect(JSON.parse(r.items.find((i) => i.name === '创建用户').request.body)).toEqual({ name: 'tom' })
    expect(r.items.find((i) => i.name === '表单').request.bodyType).toBe('form-urlencoded')
  })

  it('OpsTool backup roundtrip', () => {
    const r = parseImportText(JSON.stringify(buildOpsToolBackup(groups, items)), 'backup.json')
    expect(r.format).toBe('opstool')
    expect(r.items.length).toBe(4)
  })
})
