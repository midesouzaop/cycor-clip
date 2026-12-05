# ClipMind — Android MVP

Aplicativo Android independente, desenvolvido em Kotlin + Jetpack Compose.

## Funcionalidades desta primeira versão
- Seleção de vídeo armazenado no aparelho.
- Escolha de duração: 1, 5 ou 10 minutos.
- Exportação local do segmento inicial sem reencodificação, usando MediaExtractor + MediaMuxer.
- Processamento em segundo plano com WorkManager e notificação.
- Sem cadastro, conta externa, chave de API ou assinatura.

## Ainda não implementado
- IA para identificar assuntos e selecionar os melhores trechos.
- Transcrição e legendas sincronizadas.
- Reenquadramento vertical com rastreamento de rosto.
- Geração de capas.
- Importação de vídeos por URL do YouTube.

Este MVP é um primeiro motor de corte, não a versão inteligente completa.

## Compilação
O GitHub Actions deverá compilar o APK debug em push para main ou manualmente.

## Saída
O vídeo exportado é salvo em Movies/ClipMind no diretório externo privado do aplicativo.
