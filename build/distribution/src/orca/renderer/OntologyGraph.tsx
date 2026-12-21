import { useMemo } from 'react'
import { graphlib, layout } from '@dagrejs/dagre'
import { Background, Controls, Handle, MarkerType, Position, ReactFlow, type Edge, type Node, type NodeProps } from '@xyflow/react'
import '@xyflow/react/dist/style.css'

export type ObjectNode = { iri: string; type: string; typeLabel?: string; label: string; state?: string }
export type Relation = { source: string; target: string; property: string; label: string }
export type Scene = { nodes: ObjectNode[]; edges: Relation[]; limited?: boolean }

const width = 222
const height = 90
type Card = Node<ObjectNode, 'object'>

function ObjectCard({ data, selected }: NodeProps<Card>): React.JSX.Element {
  return (
    <div className={`relative h-full overflow-hidden rounded-xl border bg-card px-3.5 py-2 text-card-foreground shadow-sm ${selected ? 'border-violet-500 ring-2 ring-violet-400/35' : 'border-border'}`} title={data.label}>
      <Handle type="target" position={Position.Left} isConnectable={false} />
      <div className="truncate text-xs font-medium text-violet-500 dark:text-violet-300">{data.typeLabel}</div>
      <div className="mt-0.5 line-clamp-2 break-words text-[13px] font-semibold leading-[17px]">{data.label}</div>
      {data.state && <span className="mt-0.5 block truncate text-[11px] text-muted-foreground">{data.state}</span>}
      <Handle type="source" position={Position.Right} isConnectable={false} />
    </div>
  )
}

const nodeTypes = { object: ObjectCard }

export function OntologyGraph({
  scene, selected, onSelect
}: {
  scene: Scene
  selected: string | null
  onSelect: (iri: string) => void
}): React.JSX.Element {
  const positions = useMemo(() => {
    const graph = new graphlib.Graph({ multigraph: true }).setGraph({
      rankdir: 'LR', ranksep: 148, nodesep: 35
    }).setDefaultEdgeLabel(() => ({}))
    for (const node of scene.nodes) graph.setNode(node.iri, { width, height })
    for (const edge of scene.edges) graph.setEdge(edge.source, edge.target, {}, edge.property)
    layout(graph)
    return new Map(scene.nodes.map(({ iri }) => {
      const node = graph.node(iri)
      return [iri, { x: node.x - width / 2, y: node.y - height / 2 }]
    }))
  }, [scene])
  const nodes: Card[] = scene.nodes.map(node => ({
    id: node.iri, type: 'object', data: node, width, height, ariaLabel: node.label,
    position: positions.get(node.iri) ?? { x: 0, y: 0 }, selected: selected === node.iri
  }))
  const edges: Edge[] = scene.edges.map((edge, index) => ({
    id: String(index), source: edge.source, target: edge.target,
    label: scene.edges.length < 10 || edge.source === selected || edge.target === selected
      ? edge.label : undefined,
    type: 'smoothstep', markerEnd: { type: MarkerType.ArrowClosed },
    labelStyle: { fill: 'var(--foreground)', fontSize: 11 },
    labelBgStyle: { fill: 'var(--card)' },
    labelBgPadding: [7, 4], labelBgBorderRadius: 4
  }))
  return (
    <ReactFlow
      nodeTypes={nodeTypes} nodes={nodes} edges={edges} fitView fitViewOptions={{ maxZoom: 1.15, padding: 0.2 }}
      nodesDraggable={false} nodesConnectable={false} edgesFocusable={false}
      onNodeClick={(_event, node) => onSelect(node.id)}
      onSelectionChange={({ nodes: selectedNodes }) => {
        if (selectedNodes[0] && selectedNodes[0].id !== selected) onSelect(selectedNodes[0].id)
      }}
      className="bg-muted/35"
    >
      <Background gap={18} size={1} color="var(--muted-foreground)" className="opacity-30" />
      <Controls showInteractive={false} position="bottom-left" />
    </ReactFlow>
  )
}
